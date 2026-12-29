import ast
import ctypes
import errno
import gc
import json
import os
import platform
import signal
import sys
import tempfile
import traceback
import inspect
import uuid
import logging
from multiprocessing.connection import Connection
from types import ModuleType
from typing import Any, Type, Union, List, Optional, Tuple

from flask.json.provider import DefaultJSONProvider
from opik.evaluation.metrics import BaseMetric
from opik.evaluation.metrics.score_result import ScoreResult
from .payload_types import PayloadType

# Set up logging for the worker
logger = logging.getLogger("process_worker")
handler = logging.StreamHandler(sys.stderr)
formatter = logging.Formatter(
    "[%(asctime)s] Worker PID %(process)d: [%(levelname)s] %(message)s"
)
handler.setFormatter(formatter)
if not logger.hasHandlers():
    logger.addHandler(handler)
logger.setLevel(logging.INFO)

# Key of the request id in a command, echoed by its reply.
REQUEST_ID_KEY = "request_id"
# Key of the result in a reply to a command.
RESULT_KEY = "result"
# Key of the READY reply from a worker that could not be isolated, holding the reason.
ISOLATION_ERROR_KEY = "isolation_error"
# The account an isolated worker runs as: it owns no files and has no capabilities.
UNPRIVILEGED_ID = 65534
_PR_SET_PDEATHSIG = 1
_PR_SET_DUMPABLE = 4
_PR_SET_SECCOMP = 22
_PR_SET_NO_NEW_PRIVS = 38
_SECCOMP_MODE_FILTER = 2
_SECCOMP_RET_KILL_PROCESS = 0x80000000
_SECCOMP_RET_ERRNO_EPERM = 0x00050000 | errno.EPERM
_SECCOMP_RET_ALLOW = 0x7FFF0000
_BPF_LD_W_ABS = 0x20
_BPF_JEQ_K = 0x15
_BPF_JGE_K = 0x35
_BPF_RET_K = 0x06
_X32_SYSCALL_BIT = 0x40000000
# Per machine: audit arch and the syscalls refused with EPERM, i.e. socket, socketpair,
# io_uring_setup (it can open sockets too), ptrace, process_vm_readv, process_vm_writev.
_SECCOMP_ARCHES = {
    "x86_64": (0xC000003E, (41, 53, 425, 101, 310, 311)),
    "aarch64": (0xC00000B7, (198, 199, 425, 117, 270, 271)),
}
# Everything else in the inherited environment may carry credentials user code has no use for.
ISOLATED_ENV_KEYS = (
    "PATH",
    "LANG",
    "LC_ALL",
    "LC_CTYPE",
    "TZ",
    "LITELLM_MODE",
    "PYTHONNODEBUGRANGES",
    "PYTHONDONTWRITEBYTECODE",
)


def get_metric_class(module: ModuleType) -> Optional[Type[BaseMetric]]:
    for _, cls in inspect.getmembers(module, inspect.isclass):
        # A BaseMetric subclass DEFINED in this module — not one merely imported
        # into it (e.g. `from opik.evaluation.metrics import Equals`), which would
        # otherwise be instantiated instead of the user's class. inspect.getmembers
        # is name-sorted, so the first match is the alphabetically-first defined
        # subclass, matching the build-time _find_basemetric_classdef selection.
        if (
            issubclass(cls, BaseMetric)
            and cls is not BaseMetric
            and cls.__module__ == module.__name__
        ):
            return cls
    return None


def _basemetric_aliases(tree: ast.AST) -> set:
    """Local names that refer to ``BaseMetric``, resolved from import statements.

    Always includes the literal ``"BaseMetric"``; additionally picks up the
    ``from opik.evaluation.metrics import BaseMetric as BM`` alias case so a base
    written as ``BM`` is still recognized.
    """
    aliases = {"BaseMetric"}
    for node in ast.walk(tree):
        if isinstance(node, ast.ImportFrom):
            for alias in node.names:
                if alias.name == "BaseMetric" and alias.asname:
                    aliases.add(alias.asname)
    return aliases


def _top_level_classdefs(tree: ast.AST) -> List[ast.ClassDef]:
    """Module-level ClassDefs only — the classes that become module attributes
    after exec, i.e. exactly what runtime ``inspect.getmembers`` sees. Excludes
    classes nested in a method or another class, which a broad ``ast.walk`` would
    otherwise pick up (and which runtime ``get_metric_class`` never instantiates).
    """
    return [node for node in getattr(tree, "body", []) if isinstance(node, ast.ClassDef)]


def _class_base_names(node: ast.ClassDef) -> set:
    """The (last-segment) names of a ClassDef's declared bases, e.g. ``BaseMetric``
    for both ``class X(BaseMetric)`` and ``class X(pkg.BaseMetric)``."""
    names = set()
    for base in node.bases:
        name = (
            base.id
            if isinstance(base, ast.Name)
            else base.attr
            if isinstance(base, ast.Attribute)
            else None
        )
        if name:
            names.add(name)
    return names


def _find_basemetric_classdef(tree: ast.AST) -> Optional[ast.ClassDef]:
    """The ClassDef that subclasses ``BaseMetric`` (directly or transitively via
    another class defined in the same file), or None.

    Static counterpart to :func:`get_metric_class` used at build time so no user
    code is executed. Matches a base written as ``BaseMetric``,
    ``something.BaseMetric``, or an ``import ... as`` alias of ``BaseMetric``.
    Indirect subclassing through an intermediate class DEFINED in the file is
    resolved transitively so the selection matches runtime ``issubclass`` (a base
    that is IMPORTED, not defined here, still can't be resolved statically — the
    caller then falls back rather than reject; see :func:`validate_user_code`).

    When a file declares more than one metric class, the class is picked
    **alphabetically by name** to match :func:`get_metric_class`, which iterates
    ``inspect.getmembers`` (name-sorted) at scoring time. Selecting the same
    class in both places keeps the statically-inferred ``score()`` signature
    flags (``accepts_var_keyword`` / ``score_params``) and metric name consistent
    with the class actually instantiated — otherwise the wrong signature/name
    could be applied and every trial would silently score 0.0 / miss its name.
    """
    aliases = _basemetric_aliases(tree)

    class_defs: dict = {}  # name -> ClassDef (last definition wins, as at runtime)
    base_names: dict = {}  # name -> set of declared base names
    for node in _top_level_classdefs(tree):
        class_defs[node.name] = node
        base_names[node.name] = _class_base_names(node)

    # Seed with classes that DIRECTLY subclass a BaseMetric alias, then
    # transitively add any class that subclasses an already-known metric class
    # defined in the file — mirroring runtime issubclass following the chain.
    metric_names = {n for n, bases in base_names.items() if bases & aliases}
    changed = True
    while changed:
        changed = False
        for name, bases in base_names.items():
            if name not in metric_names and (bases & metric_names):
                metric_names.add(name)
                changed = True

    if not metric_names:
        return None
    return class_defs[min(metric_names)]


def _score_funcdef(cls: ast.ClassDef):
    for node in cls.body:
        if (
            isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))
            and node.name == "score"
        ):
            return node
    return None


def _score_accepts_var_keyword_ast(cls: ast.ClassDef) -> bool:
    """Whether ``score()`` declares ``**kwargs`` (VAR_KEYWORD), read statically.

    A strict signature such as ``score(self, output, reference)`` must NOT
    receive extra dataset columns as unexpected keywords; a ``**kwargs``
    signature absorbs the remaining columns (studio/metrics.py data assembly).
    Permissive default (``True``) when no ``score()`` is found so we never starve
    a metric of columns — preserving the historical full-splat behavior.
    """
    score = _score_funcdef(cls)
    if score is None:
        return True
    return score.args.kwarg is not None


def _score_params_ast(cls: ast.ClassDef) -> List[str]:
    """Declared ``score()`` parameter names (excluding ``self``), read statically.

    Used to restrict the kwargs passed to a strict (no-``**kwargs``) signature so
    only its declared params are supplied — never extra dataset columns.
    """
    score = _score_funcdef(cls)
    if score is None:
        return []
    args = score.args
    names = [
        p.arg
        for p in (list(args.posonlyargs) + list(args.args) + list(args.kwonlyargs))
    ]
    return [n for n in names if n != "self"]


def _metric_name_ast(cls: ast.ClassDef) -> Optional[str]:
    """Best-effort static metric name, tried in order: the string literal passed
    to a ``super().__init__(name="...")`` (or ``BaseMetric.__init__(..., name=)``)
    call — the most common idiom; else the string default of ``__init__``'s
    ``name`` param; else a class-level ``name = "..."``; else None (caller falls
    back to "code"). Dynamic/computed names aren't resolvable statically."""
    init = next(
        (
            n
            for n in cls.body
            if isinstance(n, ast.FunctionDef) and n.name == "__init__"
        ),
        None,
    )
    if init is not None:
        # Names this class's declared bases so we only trust a name passed to the
        # *base* constructor, not an unrelated helper's __init__.
        base_names = set()
        for base in cls.bases:
            if isinstance(base, ast.Name):
                base_names.add(base.id)
            elif isinstance(base, ast.Attribute):
                base_names.add(base.attr)

        def _is_base_constructor_call(call: ast.Call) -> bool:
            """True only for ``super().__init__(...)`` or ``<Base>.__init__(...)``
            where ``<Base>`` is one of this class's declared bases — NOT any
            incidental ``Helper.__init__(...)`` in the metric's ``__init__`` body
            (which would otherwise misname the objective)."""
            func = call.func
            if not (isinstance(func, ast.Attribute) and func.attr == "__init__"):
                return False
            value = func.value
            # super().__init__(...)
            if (
                isinstance(value, ast.Call)
                and isinstance(value.func, ast.Name)
                and value.func.id == "super"
            ):
                return True
            # <Base>.__init__(...) with <Base> a declared base of this class
            if isinstance(value, ast.Name) and value.id in base_names:
                return True
            if isinstance(value, ast.Attribute) and value.attr in base_names:
                return True
            return False

        # Common idiom: no `name` param, name passed straight to the base
        # constructor — ``super().__init__(name="my_metric")``.
        for node in ast.walk(init):
            if isinstance(node, ast.Call) and _is_base_constructor_call(node):
                for kw in node.keywords:
                    if (
                        kw.arg == "name"
                        and isinstance(kw.value, ast.Constant)
                        and isinstance(kw.value.value, str)
                    ):
                        return kw.value.value
        args = init.args
        positional = list(args.posonlyargs) + list(args.args)
        defaults = list(args.defaults)
        if defaults:
            for p, d in zip(positional[-len(defaults) :], defaults):
                if (
                    p.arg == "name"
                    and isinstance(d, ast.Constant)
                    and isinstance(d.value, str)
                ):
                    return d.value
        for p, d in zip(args.kwonlyargs, args.kw_defaults):
            if (
                p.arg == "name"
                and isinstance(d, ast.Constant)
                and isinstance(d.value, str)
            ):
                return d.value
    for node in cls.body:
        if isinstance(node, ast.Assign) and any(
            isinstance(t, ast.Name) and t.id == "name" for t in node.targets
        ):
            if isinstance(node.value, ast.Constant) and isinstance(
                node.value.value, str
            ):
                return node.value.value
    return None


def to_scores(score_result: Union[ScoreResult, List[ScoreResult]]) -> List[ScoreResult]:
    scores = []
    if isinstance(score_result, ScoreResult):
        scores = [score_result]
    elif isinstance(score_result, list):
        for item in score_result:
            if isinstance(item, ScoreResult):
                scores.append(item)
    return scores


def user_facing_stacktrace(skip_frames: int = 1) -> str:
    """Format the current exception with this module's own frames dropped.

    Walks frames rather than slicing a fixed number of leading lines, so the
    exception line survives however short the traceback is. A failure raised while
    binding the call arguments has no user frame at all, so a fixed slice could
    remove the message itself and report a cause of "".
    """
    exc_type, exc, tb = sys.exc_info()
    for _ in range(skip_frames):
        if tb is None:
            break
        tb = tb.tb_next
    # The exception leads because the caller truncates this message to its first 500
    # characters, so frames are what gets lost on a deep traceback, not the cause.
    # format_exception_only rather than slicing the formatted list: for a SyntaxError
    # the first entry is the offending location, not a header.
    cause = "".join(traceback.format_exception_only(exc_type, exc)).rstrip()
    frames = "".join(traceback.format_tb(tb)).rstrip()
    return f"{cause}\n{frames}" if frames else cause


def run_user_code(code: str, data: dict, payload_type: Optional[str] = None) -> dict:
    """
    Run the scoring logic with the provided code and data.
    For trace_thread type, pass data as first positional argument.
    """
    module = ModuleType(str(uuid.uuid4()))

    try:
        exec(code, module.__dict__)
    except Exception as e:
        stacktrace = user_facing_stacktrace()
        return {
            "code": 400,
            "error": f"Field 'code' contains invalid Python code: {stacktrace}",
        }

    metric_class = get_metric_class(module)
    if metric_class is None:
        return {
            "code": 400,
            "error": "Field 'code' in the request doesn't contain a subclass implementation of 'opik.evaluation.metrics.BaseMetric'",
        }

    score_result: Union[ScoreResult, List[ScoreResult]] = []
    try:
        metric = metric_class()

        # Handle trace_thread type differently - pass data as first positional argument
        if payload_type == PayloadType.TRACE_THREAD.value:
            score_result = metric.score(data)
        else:
            # Regular scoring - unpack data as keyword arguments
            score_result = metric.score(**data)
    except Exception as e:
        stacktrace = user_facing_stacktrace()
        return {
            "code": 400,
            "error": f"The provided 'code' and 'data' fields can't be evaluated: {stacktrace}",
        }

    scores = to_scores(score_result)

    return {"scores": [score.__dict__ for score in scores]}


def validate_user_code(code: str) -> dict:
    """Statically validate a metric's ``code`` via ``ast`` — WITHOUT executing it.

    Build-time counterpart to :func:`run_user_code`. It only *parses* the code
    (``ast.parse``, never ``exec``) to (a) catch syntax errors, (b) confirm a
    ``BaseMetric`` subclass is present, and (c) extract the metric ``name`` plus
    the ``score()`` parameter shape. **No untrusted user code runs at build
    time** — neither module-level statements nor ``__init__`` — closing the
    earlier gap where those ran in-process outside the sandbox. The only
    execution of user code remains ``score()`` at scoring time, which still
    honors ``PYTHON_CODE_EXECUTOR_STRATEGY`` (docker/process) via
    ``studio/metrics.py::_run_code_metric``.

    Not running ``score()`` also fixes the original false-rejection (OPIK-7172):
    the previous probe ran ``score(output="")`` with no dataset columns, so any
    metric requiring a dataset-derived keyword was wrongly rejected at build.

    Error taxonomy mirrors the sandbox executor's ``scoring_runner.py``:

    - invalid Python (syntax error)
    - no ``BaseMetric`` subclass present

    Returns ``{"name", "accepts_var_keyword", "score_params"}`` on success
    (``name`` may be ``None`` when it isn't a static string literal — the caller
    falls back to "code"; ``score_params`` lists ``score()``'s declared
    parameters excluding ``self``, used to restrict a strict signature's kwargs),
    or ``{"code": 400, "error": <message>}`` on failure. Indirect subclassing
    and dynamically-computed names aren't resolvable statically.
    """
    try:
        tree = ast.parse(code)
    except SyntaxError as exc:
        return {
            "code": 400,
            "error": f"Field 'code' contains invalid Python code: {exc}",
        }

    metric_class = _find_basemetric_classdef(tree)
    if metric_class is None:
        # No class statically resolves to a BaseMetric subclass. A metric whose
        # only link to BaseMetric is through an IMPORTED base (e.g.
        # `from x import MyBase; class My(MyBase)`) is not statically resolvable,
        # yet runtime get_metric_class (issubclass) instantiates it fine — so
        # hard-rejecting here would regress a previously-working metric.
        class_defs = _top_level_classdefs(tree)
        if not class_defs:
            # No class at all -> definitely not a metric -> build-time reject.
            return {
                "code": 400,
                "error": "Field 'code' in the request doesn't contain a subclass implementation of 'opik.evaluation.metrics.BaseMetric'",
            }
        # Best-effort mirror of runtime get_metric_class (name-sorted, defined-
        # only): a metric declares score(), so read the name + signature flags
        # from the alphabetically-first defined class that declares one. This
        # keeps a STRICT imported-base metric from being force-splatted (masked
        # 0.0) and preserves its name. If no defined class declares score() (it
        # is inherited from the imported base), we can't infer the signature —
        # fall back to permissive defaults and defer to runtime.
        scored = sorted(
            (c for c in class_defs if _score_funcdef(c) is not None),
            key=lambda node: node.name,
        )
        if not scored:
            return {"name": None, "accepts_var_keyword": True, "score_params": []}
        metric_class = scored[0]

    return {
        "name": _metric_name_ast(metric_class),
        "accepts_var_keyword": _score_accepts_var_keyword_ast(metric_class),
        "score_params": _score_params_ast(metric_class),
    }


def required_score_params(code: str) -> List[str]:
    """``score()`` parameters with no default that can be passed by keyword.

    Static because this runs before any user code does, and outside the sandbox:
    the metric object is never constructed here. Returns nothing whenever the class
    this reads cannot be shown to be the one :func:`get_metric_class` will
    instantiate -- filling from a different class injects a keyword the real metric
    rejects, which is worse than not filling at all. The sandbox runner's selection
    lacks the ``__module__`` filter, so there an imported metric can still be the one
    instantiated; the opik SDK's metrics take ``**ignored_kwargs``, which absorbs it.

    That covers three ways of being unsure. No class resolves statically, so there
    is nothing to read; one resolves but another class sorts ahead of it and could
    be a metric through a base this cannot see, in which case runtime picks that
    one; or the resolved class inherits ``score()`` rather than declaring it, which
    would mean reproducing the MRO from source.

    The receiver is dropped by position rather than by the name ``self``, which is
    only a convention: filling it would make the call pass two values for the same
    parameter. Positional-only parameters are excluded because ``score(**data)``
    cannot supply them at all.
    """
    try:
        tree = ast.parse(code)
    except Exception:
        # Anything unparseable yields no names, so the call dispatches exactly as it
        # would have. Deliberately broad: this runs in the request thread, ahead of
        # the executor, and `code` is untyped JSON.
        return []
    metric_class = _find_basemetric_classdef(tree)
    if metric_class is None:
        return []
    # Any earlier-sorting class with a base may be a metric through it, and would be
    # the one runtime instantiates. One with no bases at all cannot be a metric.
    for node in _top_level_classdefs(tree):
        if node.name < metric_class.name and node.bases:
            return []
    score = _score_funcdef(metric_class)
    if score is None:
        return []
    # posonlyargs precede args; the receiver is the first of the two combined.
    positional = score.args.posonlyargs + score.args.args
    fillable = positional[max(len(score.args.posonlyargs), 1):]
    # Defaults align to the tail and may cover the receiver too, so this can go
    # negative -- which as a slice bound would keep the wrong prefix.
    required = fillable[: max(0, len(fillable) - len(score.args.defaults))]
    names = [a.arg for a in required]
    names += [
        a.arg
        for a, default in zip(score.args.kwonlyargs, score.args.kw_defaults)
        if default is None
    ]
    return names


class _SockFilter(ctypes.Structure):
    _fields_ = [("code", ctypes.c_ushort), ("jt", ctypes.c_ubyte), ("jf", ctypes.c_ubyte), ("k", ctypes.c_uint)]


class _SockFprog(ctypes.Structure):
    _fields_ = [("len", ctypes.c_ushort), ("filter", ctypes.POINTER(_SockFilter))]


def _prctl(option: int, arg2: int, arg3: int = 0) -> None:
    prctl = ctypes.CDLL(None, use_errno=True).prctl
    # The kernel reads unsigned longs and rejects non-zero unused arguments.
    prctl.argtypes = [ctypes.c_int] + [ctypes.c_ulong] * 4
    if prctl(option, arg2, arg3, 0, 0) != 0:
        err = ctypes.get_errno()
        raise OSError(err, os.strerror(err))


def seccomp_program(machine: str) -> List[Tuple[int, int, int, int]]:
    """BPF program refusing socket creation and process inspection; other ABIs are killed."""
    if machine not in _SECCOMP_ARCHES:
        raise OSError(f"no seccomp filter for machine {machine!r}")
    audit_arch, denied = _SECCOMP_ARCHES[machine]
    checks = [(_BPF_JEQ_K, nr) for nr in denied]
    if machine == "x86_64":
        checks.append((_BPF_JGE_K, _X32_SYSCALL_BIT))
    # Each check jumps over the remaining checks and ALLOW to land on the final EPERM.
    return [
        (_BPF_LD_W_ABS, 0, 0, 4),  # seccomp_data.arch
        (_BPF_JEQ_K, 1, 0, audit_arch),
        (_BPF_RET_K, 0, 0, _SECCOMP_RET_KILL_PROCESS),
        (_BPF_LD_W_ABS, 0, 0, 0),  # seccomp_data.nr
        *((op, len(checks) - i, 0, k) for i, (op, k) in enumerate(checks)),
        (_BPF_RET_K, 0, 0, _SECCOMP_RET_ALLOW),
        (_BPF_RET_K, 0, 0, _SECCOMP_RET_ERRNO_EPERM),
    ]


def _install_seccomp_filter() -> None:
    program = seccomp_program(platform.machine())
    filters = (_SockFilter * len(program))(*program)
    fprog = _SockFprog(len(program), filters)
    _prctl(_PR_SET_SECCOMP, _SECCOMP_MODE_FILTER, ctypes.addressof(fprog))


def _check_platform() -> None:
    if sys.platform != "linux":
        raise OSError(f"needs Linux, not {sys.platform}")


def _replace_inherited_descriptors(keep_fd: int) -> None:
    """Point every descriptor inherited from the parent at /dev/null, except the pipe and stderr.

    The seccomp filter only stops new sockets, and open files, pipes and sockets of the parent
    would otherwise stay readable. stderr stays because worker logs go there; stdin and stdout
    are replaced too, since a Studio job's stdout carries its result. dup2 rather than close
    keeps the numbers taken, so objects that still hold them can't later close a descriptor
    user code opened.
    """
    devnull = os.open(os.devnull, os.O_RDWR)
    try:
        # The listing includes its own directory descriptor, closed by then; dup2 just reopens it on /dev/null.
        for fd in map(int, os.listdir("/proc/self/fd")):
            if fd not in (2, keep_fd, devnull):
                os.dup2(devnull, fd)
    finally:
        os.close(devnull)


def _drop_privileges() -> None:
    os.setgroups([])
    os.setgid(UNPRIVILEGED_ID)
    os.setuid(UNPRIVILEGED_ID)


def _strip_environment() -> None:
    # Imported here: posix exists only on POSIX systems, and this runs after the platform check.
    import posix

    kept = {key: os.environ[key] for key in ISOLATED_ENV_KEYS if key in os.environ}
    os.environ.clear()
    # os.environ is a copy; the posix module keeps the original mapping too.
    posix.environ.clear()
    os.environ.update(kept, HOME=tempfile.gettempdir())


def isolate_worker(keep_fd: int) -> None:
    """Cut this worker off from the network, the pod's credentials and other processes.

    Needs Linux and root with CAP_SETUID/CAP_SETGID, which root has by default; no other
    capability. Non-dumpable keeps sibling workers, which share the unprivileged account,
    from reading this one, and no_new_privs is what lets an unprivileged process install
    the seccomp filter. Raises naming the failed step, so a worker asked to be isolated
    never runs user code without it.
    """
    steps = (
        ("check platform", _check_platform),
        ("replace inherited descriptors", lambda: _replace_inherited_descriptors(keep_fd)),
        ("strip environment", _strip_environment),
        (f"switch to uid {UNPRIVILEGED_ID}", _drop_privileges),
        ("set no_new_privs", lambda: _prctl(_PR_SET_NO_NEW_PRIVS, 1)),
        ("set non-dumpable", lambda: _prctl(_PR_SET_DUMPABLE, 0)),
        # The uid change clears it, so it comes after: a worker never outlives the thread that started it.
        ("set parent-death signal", lambda: _prctl(_PR_SET_PDEATHSIG, signal.SIGKILL)),
        ("install seccomp filter", _install_seccomp_filter),
    )
    for name, step in steps:
        try:
            step()
        except Exception as e:
            raise OSError(f"{name} failed: {e}") from e


def _json_value(value: Any) -> Any:
    """A JSON value for what json can't encode itself, as the evaluator endpoint encoded it when replies were pickled.

    Flask's encoder first (dates, Decimal, UUID, dataclasses), so the endpoint's response is unchanged;
    then array-likes and their scalars (numpy, tensors) via tolist(), which Studio read as numbers in-process.
    Anything else still raises TypeError.
    """
    try:
        return DefaultJSONProvider.default(value)
    except TypeError:
        tolist = getattr(value, "tolist", None)
        if callable(tolist):
            return tolist()
        raise


def send_reply(connection: Connection, reply: Any) -> None:
    """Replies go out as JSON, so the parent reads them as data, not objects."""
    connection.send_bytes(json.dumps(reply, default=_json_value).encode())


def worker_process_main(connection: Connection, isolate: bool = False) -> None:
    # Objects inherited from the parent are never collected here, so a full collection doesn't write
    # to, and so copy, every page this worker shares with the parent.
    gc.freeze()
    # Workers should ignore SIGINT; parent ProcessExecutor will manage shutdown.
    signal.signal(signal.SIGINT, signal.SIG_IGN)
    # A forked worker inherits the parent's SIGTERM handler, which would run the parent's
    # cleanup here; terminate_worker expects SIGTERM to simply end the worker.
    signal.signal(signal.SIGTERM, signal.SIG_DFL)
    # A worker forked from the backend copies its memory, job credential keys included; it never decrypts one.
    # Looked up, not imported: a worker whose parent never loaded the module has no keys to drop.
    job_credentials = sys.modules.get("opik_backend.job_credentials")
    if job_credentials is not None:
        job_credentials.forget_keys()

    if isolate:
        try:
            isolate_worker(connection.fileno())
        except OSError as e:
            # isolate_worker raises only OSError, naming the step; the parent logs the cause once for the whole pool.
            try:
                send_reply(connection, {"code": 500, "error": f"Worker isolation failed: {e}", ISOLATION_ERROR_KEY: str(e)})
            except OSError as send_e:
                logger.warning(f"Could not report the isolation failure to the parent: {type(send_e).__name__}")
            # A forked worker must not run the parent's exit handlers.
            os._exit(1)

    try:
        # Signal READY to the parent process via the pipe
        send_reply(connection, "READY")

        # Keep reading commands until told to exit or pipe closes
        while True:
            # Every reply to a command carries the command's request id, so the parent never takes
            # bytes written to the pipe by user code, in this request or an earlier one, as the reply.
            request_id: Optional[str] = None
            try:
                # Read a command from the pipe - this will block until we get a command
                command_data = connection.recv()
                if command_data is None or command_data.get("command") == "EXIT":
                    break

                # Only code and data reach user code, never the command itself.
                request_id = command_data.get(REQUEST_ID_KEY)
                code = command_data.get("code", "")
                input_data = command_data.get("data", {})
                payload_type = command_data.get("payload_type")
                del command_data

                # Execute the code
                result = run_user_code(code, input_data, payload_type)

                # Return the result via the pipe
                send_reply(connection, {REQUEST_ID_KEY: request_id, RESULT_KEY: result})
            except EOFError as e:
                # This occurs when the parent closes the pipe, e.g., during shutdown.
                # The worker will break from its loop and be terminated by SIGTERM from the parent.
                logger.info(
                    f"Received EOF error, probably parent closed the pipe: {str(e)}"
                )
                break
            except Exception as e:
                # Report any errors via the pipe
                error_msg = {
                    "code": 500,
                    "error": f"Worker error: {str(e)}",
                    "traceback": traceback.format_exc(),
                }
                try:
                    send_reply(connection, {REQUEST_ID_KEY: request_id, RESULT_KEY: error_msg})
                except OSError as send_e:
                    logger.error(f"Failed to send error to parent: {type(send_e).__name__}")
                logger.error(f"Encountered error: {e}")
                logger.error(traceback.format_exc())

    except Exception as e:
        # If we get an error during initialization, log it and exit
        # Also try to send error over pipe if possible
        error_payload = {
            "code": 500,
            "error": f"Worker initialization error: {str(e)}",
            "traceback": traceback.format_exc(),
        }
        try:
            send_reply(connection, error_payload)
        except OSError as send_e:
            # The pipe might not be usable; the error itself is logged below.
            logger.warning(f"Could not report the initialization error to the parent: {type(send_e).__name__}")
        logger.error(f"Worker initialization error: {str(e)}\n{traceback.format_exc()}")
        sys.exit(1)

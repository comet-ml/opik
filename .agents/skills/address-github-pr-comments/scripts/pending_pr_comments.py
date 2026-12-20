#!/usr/bin/env python3
# Single source of truth for "which PR feedback is still waiting for an answer".
# Used by /address-github-pr-comments (Step 3) and by the pr-comments-watch step
# that checks a PR again after each push. Read-only against GitHub: it never
# posts, edits or resolves anything. Python standard library + the gh CLI only.

import argparse
import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path

DEFAULT_REPO = "comet-ml/opik"

REPLY_MARKER = "via /address-github-pr-comments"
REVIEW_MARKER = "via /review-github-pr"

# Accounts whose comments are never review feedback: CI timing tables, test
# environment notices, nightly cleanup, and Copilot answering our own requests.
IGNORED_LOGINS = {
    "github-actions",
    "comet-ci-bot",
    "copilot-swe-agent",
    "codecov",
    "dependabot",
    "vercel",
    "netlify",
}
# Except: a QA radar comment that reports failed flows is something to act on.
QA_RADAR_LOGIN = "comet-ci-bot"
QA_RADAR_PREFIX = "### QA radar"
QA_RADAR_FAILED = re.compile(r"^###\s*QA radar\s*·\s*❌")

# AI reviewers whose reply after our answer acknowledges it ("Got it",
# "Understood") rather than reopening the point, and whose "Commit <sha>
# **addressed** this comment" notes report a resolution.
ACKNOWLEDGING_REVIEWERS = {"baz-reviewer"}
RESOLUTION_NOTICE = "**addressed** this comment"

# Issue-thread comments that are summaries, not feedback.
IGNORED_BODY_PREFIXES = ("<!-- baz-pr-header -->",)

QUOTE_LIMIT = 280
QUOTE_HEADER = re.compile(r"^>\s*@\S+ wrote\b")

DEFAULT_SCHEDULE = (600, 1800, 3600, 7200, 14400, 28800)
DEFAULT_REPEAT = 28800
DEFAULT_WINDOW = 72 * 3600
DEFAULT_POLL = 60
CLOSED_GRACE = 600
MAX_CONSECUTIVE_ERRORS = 10


def login_of(user):
    if not user:
        return ""
    login = user.get("login") or ""
    return login[: -len("[bot]")] if login.endswith("[bot]") else login


def is_ignored_login(login):
    return login in IGNORED_LOGINS


def is_qa_radar(login, body):
    return login == QA_RADAR_LOGIN and body.lstrip().startswith(QA_RADAR_PREFIX)


def is_answer(login, body, pr_author):
    if REPLY_MARKER in body:
        return True
    return login == pr_author and REVIEW_MARKER not in body


def normalize(body):
    lines = []
    for line in body.strip().split("\n"):
        line = re.sub(r"^>+ ?", "", line)
        lines.append(re.sub(r"\s+", " ", line).strip())
    text = "\n".join(lines)
    if len(text) > QUOTE_LIMIT:
        text = text[:QUOTE_LIMIT] + "…"
    return text


def extract_quote(body):
    lines = body.strip().split("\n")
    quoted = []
    for line in lines:
        if not line.startswith(">"):
            break
        quoted.append(line)
    if not quoted:
        return None
    if QUOTE_HEADER.match(quoted[0]):
        quoted = quoted[1:]
        if quoted and quoted[0].strip() == ">":
            quoted = quoted[1:]
    stripped = [re.sub(r"^> ?", "", line) for line in quoted]
    return "\n".join(stripped).strip()


def is_quote_replied(body, later_comments, pr_author):
    key = normalize(body)
    for comment in later_comments:
        reply = comment.get("body") or ""
        if not is_answer(login_of(comment.get("user")), reply, pr_author):
            continue
        if extract_quote(reply) == key:
            return True
    return False


def excerpt(body, limit=160):
    text = re.sub(r"<!--.*?-->", "", body or "", flags=re.S)
    text = re.sub(r"\s+", " ", text).strip()
    return text if len(text) <= limit else text[: limit - 1] + "…"


def last_substantive(comments, pr_author):
    # The comment that holds the ball: skip bot noise, an AI reviewer's
    # resolution notices, and its acknowledgements of an answer we already gave.
    answered = False
    holder = None
    for comment in comments:
        login = login_of(comment.get("author"))
        body = comment.get("body") or ""
        if is_ignored_login(login):
            continue
        if is_answer(login, body, pr_author):
            answered = True
            holder = comment
            continue
        if login in ACKNOWLEDGING_REVIEWERS and (RESOLUTION_NOTICE in body or answered):
            continue
        answered = False
        holder = comment
    return holder


def pending_inline(threads, pr_author):
    items = []
    for thread in threads:
        if thread.get("isResolved"):
            continue
        comments = thread.get("comments", {}).get("nodes", [])
        last = last_substantive(comments, pr_author)
        if last is None:
            continue
        login = login_of(last.get("author"))
        body = last.get("body") or ""
        if is_answer(login, body, pr_author):
            continue
        items.append(
            {
                "id": f"inline:{last.get('databaseId')}",
                "category": "inline",
                "author": login,
                "url": last.get("url"),
                "created_at": last.get("createdAt"),
                "path": thread.get("path"),
                "line": thread.get("line"),
                "outdated": bool(thread.get("isOutdated")),
                "thread_root_id": comments[0].get("databaseId"),
                "excerpt": excerpt(body),
            }
        )
    return items


def pending_issue_comments(issue_comments, pr_author):
    ordered = sorted(issue_comments, key=lambda c: c.get("created_at") or "")
    radar = [c for c in ordered if is_qa_radar(login_of(c.get("user")), c.get("body") or "")]
    latest_radar = radar[-1] if radar else None
    items = []
    for index, comment in enumerate(ordered):
        login = login_of(comment.get("user"))
        body = comment.get("body") or ""
        if is_qa_radar(login, body):
            if comment is not latest_radar or not QA_RADAR_FAILED.match(body.lstrip()):
                continue
            category = "qa-radar"
        else:
            if is_ignored_login(login):
                continue
            if body.lstrip().startswith(IGNORED_BODY_PREFIXES):
                continue
            if is_answer(login, body, pr_author):
                continue
            category = "issue-comment"
        later = ordered[index + 1 :]
        if is_quote_replied(body, later, pr_author):
            continue
        if category == "issue-comment" and any(
            is_answer(login_of(c.get("user")), c.get("body") or "", pr_author) and f"@{login}" in (c.get("body") or "")
            for c in later
        ):
            continue
        items.append(
            {
                "id": f"issue:{comment.get('id')}",
                "category": category,
                "author": login,
                "url": comment.get("html_url"),
                "created_at": comment.get("created_at"),
                "excerpt": excerpt(body),
            }
        )
    return items


def pending_review_bodies(reviews, inline_comments, issue_comments, pr_author):
    inline_count = {}
    for comment in inline_comments:
        review_id = comment.get("pull_request_review_id")
        if review_id is not None:
            inline_count[review_id] = inline_count.get(review_id, 0) + 1

    latest = {}
    for review in reviews:
        if not review.get("submitted_at"):
            continue
        login = login_of(review.get("user"))
        body = review.get("body") or ""
        if is_ignored_login(login):
            continue
        if login == pr_author and REVIEW_MARKER not in body:
            continue
        current = latest.get(login)
        if current is None or review["submitted_at"] > current["submitted_at"]:
            latest[login] = review

    ordered_issue = sorted(issue_comments, key=lambda c: c.get("created_at") or "")
    items = []
    for login, review in latest.items():
        body = review.get("body") or ""
        if not body.strip():
            continue
        state = review.get("state")
        if state == "CHANGES_REQUESTED":
            pass
        elif state == "COMMENTED":
            if inline_count.get(review.get("id"), 0) > 0:
                continue
        else:
            continue
        later = [c for c in ordered_issue if (c.get("created_at") or "") >= review["submitted_at"]]
        if is_quote_replied(body, later, pr_author):
            continue
        items.append(
            {
                "id": f"review:{review.get('id')}",
                "category": "review-body",
                "author": login,
                "url": review.get("html_url"),
                "created_at": review.get("submitted_at"),
                "state": state,
                "excerpt": excerpt(body),
            }
        )
    return items


def classify(pr, threads, issue_comments, reviews, inline_comments):
    pr_author = login_of(pr.get("user"))
    items = (
        pending_inline(threads, pr_author)
        + pending_issue_comments(issue_comments, pr_author)
        + pending_review_bodies(reviews, inline_comments, issue_comments, pr_author)
    )
    return sorted(items, key=lambda item: item.get("created_at") or "")


def pr_state(pr):
    if pr.get("merged_at"):
        return "MERGED"
    return "OPEN" if pr.get("state") == "open" else "CLOSED"


# --- gh CLI layer --------------------------------------------------------------

THREADS_QUERY = """
query($owner: String!, $name: String!, $number: Int!, $endCursor: String) {
  repository(owner: $owner, name: $name) {
    pullRequest(number: $number) {
      reviewThreads(first: 100, after: $endCursor) {
        pageInfo { hasNextPage endCursor }
        nodes {
          isResolved
          isOutdated
          path
          line
          comments(first: 100) {
            nodes { databaseId url createdAt body author { login } }
          }
        }
      }
    }
  }
}
"""


class GhError(RuntimeError):
    pass


def run(cmd, check=False):
    # Decode as UTF-8 everywhere: on Windows text=True alone would use the locale
    # code page and fail on the emoji and ❌ that review comments contain.
    return subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace", check=check)


def gh(args):
    try:
        result = run(["gh", *args])
    except FileNotFoundError as error:
        raise GhError("gh CLI not found: install it and run `gh auth login`") from error
    if result.returncode != 0:
        raise GhError(result.stderr.strip() or f"gh {' '.join(args)} failed")
    return json.loads(result.stdout) if result.stdout.strip() else None


def gh_list(repo, path):
    pages = gh(["api", "--paginate", "--slurp", f"repos/{repo}/{path}?per_page=100"])
    return [item for page in pages or [] for item in page]


def fetch_pr(repo, number):
    return gh(["api", f"repos/{repo}/pulls/{number}"])


def fetch_threads(repo, number):
    owner, name = repo.split("/", 1)
    pages = gh(
        [
            "api",
            "graphql",
            "--paginate",
            "--slurp",
            "-f",
            f"query={THREADS_QUERY}",
            "-F",
            f"owner={owner}",
            "-F",
            f"name={name}",
            "-F",
            f"number={number}",
        ]
    )
    threads = []
    for page in pages or []:
        threads.extend(page["data"]["repository"]["pullRequest"]["reviewThreads"]["nodes"])
    return threads


def fetch_pending(repo, number):
    pr = fetch_pr(repo, number)
    items = classify(
        pr,
        fetch_threads(repo, number),
        gh_list(repo, f"issues/{number}/comments"),
        gh_list(repo, f"pulls/{number}/reviews"),
        gh_list(repo, f"pulls/{number}/comments"),
    )
    return pr, items


def resolve_pr_number(repo, pr):
    if pr:
        return int(pr)
    branch = run(["git", "rev-parse", "--abbrev-ref", "HEAD"], check=True).stdout.strip()
    found = gh(["pr", "view", branch, "--repo", repo, "--json", "number"])
    return int(found["number"])


# --- watch state ---------------------------------------------------------------


def default_state_dir():
    common = run(["git", "rev-parse", "--path-format=absolute", "--git-common-dir"], check=True).stdout.strip()
    return Path(common) / "opik-pr-comments"


def pid_alive(pid):
    if os.name == "nt":
        # os.kill(pid, 0) is not a probe on Windows: signal 0 is CTRL_C_EVENT,
        # so it would interrupt the running watch. Ask the kernel instead.
        import ctypes

        kernel32 = ctypes.windll.kernel32
        handle = kernel32.OpenProcess(0x1000, False, pid)  # PROCESS_QUERY_LIMITED_INFORMATION
        if not handle:
            return False
        try:
            code = ctypes.c_ulong()
            return bool(kernel32.GetExitCodeProcess(handle, ctypes.byref(code))) and code.value == 259  # STILL_ACTIVE
        finally:
            kernel32.CloseHandle(handle)
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    return True


class State:
    def __init__(self, directory, repo, number):
        self.directory = Path(directory)
        slug = repo.replace("/", "_")
        self.path = self.directory / f"{slug}_{number}.json"
        self.pid_path = self.directory / f"{slug}_{number}.pid"

    def load(self):
        if not self.path.exists():
            return {"reported": [], "opted_out": False}
        return json.loads(self.path.read_text(encoding="utf-8"))

    def save(self, data):
        self.directory.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        tmp.write_text(json.dumps(data, indent=2), encoding="utf-8")
        tmp.replace(self.path)

    def running_pid(self):
        if not self.pid_path.exists():
            return None
        try:
            pid = int(self.pid_path.read_text(encoding="utf-8").strip())
        except ValueError:
            return None
        return pid if pid_alive(pid) else None

    def claim(self):
        self.directory.mkdir(parents=True, exist_ok=True)
        self.pid_path.write_text(str(os.getpid()), encoding="utf-8")

    def release(self):
        try:
            if self.pid_path.read_text(encoding="utf-8").strip() == str(os.getpid()):
                self.pid_path.unlink()
        except FileNotFoundError:
            pass


def offset(index, schedule, repeat):
    if index < len(schedule):
        return schedule[index]
    return schedule[-1] + repeat * (index - len(schedule) + 1)


def watch(
    fetch_meta,
    fetch_items,
    state,
    *,
    now=time.time,
    sleep=time.sleep,
    schedule=DEFAULT_SCHEDULE,
    repeat=DEFAULT_REPEAT,
    window=DEFAULT_WINDOW,
    poll=DEFAULT_POLL,
):
    # Returns (outcome, payload). outcome is "new" (payload: new items, all
    # pending items) or "stopped" (payload: reason). Only "new" warrants a prompt.
    data = state.load()
    if data.get("opted_out"):
        return "stopped", "opted out for this PR"

    meta = fetch_meta()
    head = meta["head"]
    push_at = now()
    index = 0
    closed_at = None
    errors = 0

    while True:
        if closed_at is None and meta["state"] != "OPEN":
            closed_at = now()
        elapsed = now() - push_at
        due = offset(index, schedule, repeat) <= elapsed
        final = closed_at is not None and now() - closed_at >= CLOSED_GRACE
        expired = elapsed >= window

        if due or final or expired:
            try:
                items = fetch_items()
                errors = 0
            except GhError as error:
                errors += 1
                if errors >= MAX_CONSECUTIVE_ERRORS:
                    return "stopped", f"gh kept failing: {error}"
                sleep(poll)
                continue
            data = state.load()
            if data.get("opted_out"):
                return "stopped", "opted out for this PR"
            reported = set(data.get("reported", []))
            new = [item for item in items if item["id"] not in reported]
            if new:
                data["reported"] = sorted(reported | {item["id"] for item in items})
                state.save(data)
                return "new", (new, items)
            if final:
                return "stopped", f"PR is {meta['state'].lower()} and nothing new is pending"
            if expired:
                return "stopped", "watch window ended with nothing new pending"
            while offset(index, schedule, repeat) <= elapsed:
                index += 1

        sleep(poll)
        try:
            meta = fetch_meta()
            errors = 0
        except GhError as error:
            errors += 1
            if errors >= MAX_CONSECUTIVE_ERRORS:
                return "stopped", f"gh kept failing: {error}"
            continue
        if meta["head"] != head:
            head = meta["head"]
            push_at = now()
            index = 0


# --- output ----------------------------------------------------------------------

CATEGORY_LABEL = {
    "inline": "inline comment",
    "issue-comment": "PR conversation comment",
    "review-body": "review body",
    "qa-radar": "QA radar finding",
}


def describe(item):
    line = f":{item['line']}" if item.get("line") else " (outdated)" if item.get("outdated") else ""
    where = f" {item['path']}{line}" if item.get("path") else ""
    state = f" ({item['state']})" if item.get("state") else ""
    return f"- [{CATEGORY_LABEL[item['category']]}{state}] @{item['author']}{where}: {item['excerpt']}\n  {item['url']}"


def summarize(number, url, items):
    authors = sorted({item["author"] for item in items})
    return f"{len(items)} pending on PR #{number} ({url}) from {', '.join('@' + a for a in authors)}"


def cmd_check(args):
    number = resolve_pr_number(args.repo, args.pr)
    pr, items = fetch_pending(args.repo, number)
    if args.json:
        print(
            json.dumps(
                {
                    "pr": number,
                    "url": pr.get("html_url"),
                    "state": pr_state(pr),
                    "author": login_of(pr.get("user")),
                    "items": items,
                },
                indent=2,
            )
        )
        return 0
    if not items:
        print(f"No pending PR comments to address on PR #{number} ({pr_state(pr)}).")
        return 0
    print(summarize(number, pr.get("html_url"), items))
    for item in items:
        print(describe(item))
    return 0


def cmd_watch(args):
    number = resolve_pr_number(args.repo, args.pr)
    state = State(args.state_dir or default_state_dir(), args.repo, number)
    running = state.running_pid()
    if running and running != os.getpid():
        print(f"ALREADY_WATCHING PR #{number} (pid {running}); it restarts its schedule on every push.")
        return 0
    state.claim()
    try:

        def fetch_meta():
            pr = fetch_pr(args.repo, number)
            return {"head": pr["head"]["sha"], "state": pr_state(pr), "url": pr.get("html_url")}

        outcome, payload = watch(
            fetch_meta,
            lambda: fetch_pending(args.repo, number)[1],
            state,
            schedule=tuple(args.schedule),
            repeat=args.repeat,
            window=args.window,
            poll=args.poll,
        )
    finally:
        state.release()

    if outcome == "new":
        new, items = payload
        url = f"https://github.com/{args.repo}/pull/{number}"
        print(f"NEW {len(new)} new, {summarize(number, url, items)}")
        for item in new:
            print(describe(item))
    else:
        print(f"STOPPED PR #{number}: {payload}")
    return 0


def cmd_optout(args, opted_out):
    number = resolve_pr_number(args.repo, args.pr)
    state = State(args.state_dir or default_state_dir(), args.repo, number)
    data = state.load()
    data["opted_out"] = opted_out
    state.save(data)
    print(f"PR #{number}: follow-up checks {'off' if opted_out else 'on'}.")
    return 0


def parse_args(argv):
    parser = argparse.ArgumentParser(description="Pending review feedback on a GitHub PR.")
    parser.add_argument("--repo", default=DEFAULT_REPO)
    sub = parser.add_subparsers(dest="command", required=True)

    check = sub.add_parser("check", help="List pending items once (any PR state).")
    check.add_argument("--pr", help="PR number; defaults to the current branch's PR.")
    check.add_argument("--json", action="store_true")

    watch_parser = sub.add_parser("watch", help="Check again after pushes; exit when something new is pending.")
    watch_parser.add_argument("--pr")
    watch_parser.add_argument("--state-dir")
    watch_parser.add_argument(
        "--schedule",
        type=lambda value: [int(part) for part in value.split(",")],
        default=list(DEFAULT_SCHEDULE),
        help="Seconds after the latest push for each check, comma separated.",
    )
    watch_parser.add_argument("--repeat", type=int, default=DEFAULT_REPEAT)
    watch_parser.add_argument("--window", type=int, default=DEFAULT_WINDOW)
    watch_parser.add_argument("--poll", type=int, default=DEFAULT_POLL)

    for name in ("optout", "optin"):
        toggle = sub.add_parser(name, help=f"Turn follow-up checks {'off' if name == 'optout' else 'on'} for a PR.")
        toggle.add_argument("--pr")
        toggle.add_argument("--state-dir")
    return parser.parse_args(argv)


def use_utf8_output():
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")


def main(argv=None):
    use_utf8_output()
    args = parse_args(sys.argv[1:] if argv is None else argv)
    try:
        if args.command == "check":
            return cmd_check(args)
        if args.command == "watch":
            return cmd_watch(args)
        return cmd_optout(args, args.command == "optout")
    except GhError as error:
        print(f"ERROR {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())

import asyncio
from typing import Any

import pytest

from opik_optimizer.utils.toolcalling.runtime import mcp as mcp_runtime
from opik_optimizer.utils.toolcalling.runtime import mcp_remote


def test_start_client__cleans_up_transport_and_session_on_initialize_error(
    monkeypatch: Any,
) -> None:
    class FakeTransport:
        exited = False

        async def __aenter__(self) -> tuple[object, object, object]:
            return object(), object(), object()

        async def __aexit__(self, *_args: Any) -> None:
            self.exited = True

    class FakeSession:
        exited = False

        def __init__(self, _read: object, _write: object) -> None:
            _ = _read, _write

        async def __aenter__(self) -> "FakeSession":
            return self

        async def initialize(self) -> None:
            raise RuntimeError("session init failed")

        async def __aexit__(self, *_args: Any) -> None:
            self.exited = True

    transport = FakeTransport()
    session_holder: dict[str, FakeSession] = {}

    def _fake_streamable_http_client(_url: str, **_kwargs: Any) -> FakeTransport:
        return transport

    def _fake_load_remote_sdk() -> tuple[type[FakeSession], Any]:
        class TrackingSession(FakeSession):
            def __init__(self, read: object, write: object) -> None:
                super().__init__(read, write)
                session_holder["session"] = self

        return TrackingSession, _fake_streamable_http_client

    monkeypatch.setattr(mcp_remote, "_load_remote_sdk", _fake_load_remote_sdk)

    with pytest.raises(RuntimeError, match="session init failed"):
        asyncio.run(mcp_remote._start_client("https://mcp.example.com", {}, None))

    assert transport.exited is True
    assert session_holder["session"].exited is True


class _FakeTool:
    def __init__(self, name: str) -> None:
        self.name = name


class _FakePage:
    def __init__(self, names: list[str], next_cursor: str | None) -> None:
        self.tools = [_FakeTool(n) for n in names]
        self.nextCursor = next_cursor


class _PagedSession:
    pages = {None: (["a", "b"], "c1"), "c1": (["c"], "c2"), "c2": (["d"], None)}

    def __init__(self) -> None:
        self.calls: list[str | None] = []

    async def list_tools(self, *, params: Any = None) -> _FakePage:
        cursor = getattr(params, "cursor", None)
        self.calls.append(cursor)
        names, nxt = self.pages[cursor]
        return _FakePage(names, nxt)


class _CyclingSession:
    def __init__(self, cursor: Any) -> None:
        self._cursor = cursor

    async def list_tools(self, *, params: Any = None) -> _FakePage:
        return _FakePage(["a"], self._cursor)


# Mimics mcp 1.9-1.17, where list_tools only accepts cursor=.
class _CursorOnlySession:
    def __init__(self) -> None:
        self.calls: list[str | None] = []

    async def list_tools(self, cursor: str | None = None) -> _FakePage:
        self.calls.append(cursor)
        names, nxt = _PagedSession.pages[cursor]
        return _FakePage(names, nxt)


@pytest.mark.parametrize("session_cls", [_PagedSession, _CursorOnlySession])
def test_list_all_session_tools__follows_next_cursor(
    session_cls: type[Any],
) -> None:
    session = session_cls()
    tools = asyncio.run(mcp_runtime.list_all_session_tools(session))

    assert [t.name for t in tools] == ["a", "b", "c", "d"]
    assert session.calls == [None, "c1", "c2"]


@pytest.mark.parametrize(
    ("cursor", "expected_message"),
    [
        ("loop", "repeated nextCursor"),
        (5, "invalid nextCursor"),
        ("", "invalid nextCursor"),
    ],
)
def test_list_all_session_tools__raises_on_bad_cursor(
    cursor: Any, expected_message: str
) -> None:
    with pytest.raises(RuntimeError, match=expected_message):
        asyncio.run(mcp_runtime.list_all_session_tools(_CyclingSession(cursor)))


def test_list_all_session_tools__raises_on_page_limit() -> None:
    class _EndlessSession:
        def __init__(self) -> None:
            self._n = 0

        async def list_tools(self, *, params: Any = None) -> _FakePage:
            self._n += 1
            return _FakePage(["a"], f"c{self._n}")

    with pytest.raises(RuntimeError, match="maximum tool list pages"):
        asyncio.run(mcp_runtime.list_all_session_tools(_EndlessSession()))


def test_list_all_session_tools__does_not_mask_type_error() -> None:
    class _Boom:
        async def list_tools(self, *, params: Any = None) -> _FakePage:
            if params is not None:
                raise TypeError("inner failure")
            return _FakePage(["a"], "c1")

    session = _Boom()
    with pytest.raises(TypeError, match="inner failure"):
        asyncio.run(mcp_runtime.list_all_session_tools(session))


@pytest.mark.parametrize("transport", ["stdio", "remote"])
def test_list_tools__returns_every_page(monkeypatch: Any, transport: str) -> None:
    session = _PagedSession()

    if transport == "stdio":

        class _FakeTransport:
            async def __aenter__(self) -> tuple[object, object]:
                return object(), object()

            async def __aexit__(self, *_args: Any) -> None:
                return None

        class _FakeStdioSession:
            def __init__(self, _read: object, _write: object) -> None:
                pass

            async def __aenter__(self) -> "_FakeStdioSession":
                return self

            async def __aexit__(self, *_args: Any) -> None:
                return None

            async def initialize(self) -> None:
                return None

            async def list_tools(self, *, params: Any = None) -> _FakePage:
                return await session.list_tools(params=params)

        monkeypatch.setattr(mcp_runtime, "ClientSession", _FakeStdioSession)
        monkeypatch.setattr(
            mcp_runtime, "StdioClientFactory", lambda _params: _FakeTransport()
        )
        manifest = mcp_runtime.ToolCallingManifest(
            name="test-stdio-paged", command="fake-mcp", args=[], env={}
        )
        tools = mcp_runtime.list_tools_from_manifest(manifest)
    else:

        async def _fake_get_or_create(*_args: Any, **_kwargs: Any) -> tuple[Any, Any]:
            return session, object()

        monkeypatch.setattr(mcp_remote, "_get_or_create_client", _fake_get_or_create)
        tools = mcp_remote.list_tools_from_remote("http://example.test/mcp", {})

    assert [t.name for t in tools] == ["a", "b", "c", "d"]


def test_list_all_session_tools__follows_cursor_on_real_mcp_types() -> None:
    from mcp import types

    schema = {"type": "object", "properties": {}}
    first = types.ListToolsResult.model_validate(
        {"tools": [{"name": "a", "inputSchema": schema}], "nextCursor": "c1"}
    )
    second = types.ListToolsResult.model_validate(
        {"tools": [{"name": "b", "inputSchema": schema}]}
    )

    class _Session:
        async def list_tools(self, *, params: Any = None) -> Any:
            return second if getattr(params, "cursor", None) == "c1" else first

    tools = asyncio.run(mcp_runtime.list_all_session_tools(_Session()))
    assert [t.name for t in tools] == ["a", "b"]

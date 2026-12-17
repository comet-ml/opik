import asyncio
from typing import Any

import pytest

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


def test_list_all_session_tools__follows_next_cursor() -> None:
    from opik_optimizer.utils.toolcalling.runtime import mcp

    session = _PagedSession()
    tools = asyncio.run(mcp.list_all_session_tools(session))

    assert [t.name for t in tools] == ["a", "b", "c", "d"]
    assert session.calls == [None, "c1", "c2"]


class _CyclingSession:
    def __init__(self, cursor: Any) -> None:
        self._cursor = cursor

    async def list_tools(self, *, params: Any = None) -> _FakePage:
        return _FakePage(["a"], self._cursor)


class _CursorOnlySession:
    """Mimics mcp < 1.18, where ``list_tools`` only accepts ``cursor=``."""

    def __init__(self) -> None:
        self.calls: list[str | None] = []

    async def list_tools(self, cursor: str | None = None) -> _FakePage:
        self.calls.append(cursor)
        names, nxt = _PagedSession.pages[cursor]
        return _FakePage(names, nxt)


def test_list_all_session_tools__supports_cursor_only_sessions() -> None:
    from opik_optimizer.utils.toolcalling.runtime import mcp

    session = _CursorOnlySession()
    tools = asyncio.run(mcp.list_all_session_tools(session))

    assert [t.name for t in tools] == ["a", "b", "c", "d"]
    assert session.calls == [None, "c1", "c2"]


def test_list_all_session_tools__raises_on_repeated_cursor() -> None:
    from opik_optimizer.utils.toolcalling.runtime import mcp

    with pytest.raises(RuntimeError, match="repeated nextCursor"):
        asyncio.run(mcp.list_all_session_tools(_CyclingSession("loop")))


def test_list_all_session_tools__raises_on_invalid_cursor() -> None:
    from opik_optimizer.utils.toolcalling.runtime import mcp

    with pytest.raises(RuntimeError, match="invalid nextCursor"):
        asyncio.run(mcp.list_all_session_tools(_CyclingSession(5)))


def test_list_all_session_tools__does_not_mask_type_error() -> None:
    from opik_optimizer.utils.toolcalling.runtime import mcp

    class _Boom(_PagedSession):
        async def list_tools(self, *, params: Any = None) -> _FakePage:
            if params is not None:
                raise TypeError("inner failure")
            return _FakePage(["a"], "c1")

    session = _Boom()
    with pytest.raises(TypeError, match="inner failure"):
        asyncio.run(mcp.list_all_session_tools(session))


def test_list_tools_from_remote__returns_every_page(monkeypatch: Any) -> None:
    session = _PagedSession()

    async def _fake_get_or_create(*_args: Any, **_kwargs: Any) -> tuple[Any, Any]:
        return session, object()

    monkeypatch.setattr(mcp_remote, "_get_or_create_client", _fake_get_or_create)
    tools = mcp_remote.list_tools_from_remote("http://example.test/mcp", {})

    assert [t.name for t in tools] == ["a", "b", "c", "d"]


def test_list_all_session_tools__follows_cursor_on_real_mcp_types() -> None:
    from mcp import types

    from opik_optimizer.utils.toolcalling.runtime import mcp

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

    tools = asyncio.run(mcp.list_all_session_tools(_Session()))
    assert [t.name for t in tools] == ["a", "b"]

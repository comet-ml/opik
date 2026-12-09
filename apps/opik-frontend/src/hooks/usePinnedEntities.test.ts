import { act, renderHook } from "@testing-library/react";
import { beforeEach, describe, expect, it } from "vitest";
import useAppStore from "@/store/AppStore";
import usePinnedEntities, { getPinnedEntitiesKey } from "./usePinnedEntities";

describe("usePinnedEntities", () => {
  beforeEach(() => {
    localStorage.clear();
    useAppStore.setState({ activeWorkspaceName: "ws" });
  });

  it("pins ids newest first, once each", () => {
    const { result } = renderHook(() => usePinnedEntities("dashboards"));

    act(() => result.current.pin("a"));
    act(() => result.current.pin("b"));
    act(() => result.current.pin("a"));

    expect(result.current.ids).toEqual(["b", "a"]);
    expect(result.current.isPinned("a")).toBe(true);
  });

  it("unpins", () => {
    const { result } = renderHook(() => usePinnedEntities("dashboards"));

    act(() => result.current.pin("a"));
    act(() => result.current.unpin("a"));

    expect(result.current.ids).toEqual([]);
    expect(result.current.isPinned("a")).toBe(false);
  });

  it("keeps pins per entity type, workspace and project", () => {
    const { result } = renderHook(() => usePinnedEntities("dashboards", "p1"));

    act(() => result.current.pin("a"));

    expect(
      localStorage.getItem(getPinnedEntitiesKey("dashboards", "ws", "p1")),
    ).toBe('["a"]');
    expect(
      renderHook(() => usePinnedEntities("dashboards")).result.current.ids,
    ).toEqual([]);
    expect(
      renderHook(() => usePinnedEntities("experiments", "p1")).result.current
        .ids,
    ).toEqual([]);
  });
});

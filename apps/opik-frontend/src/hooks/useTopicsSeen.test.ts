import { act, renderHook } from "@testing-library/react";
import { beforeEach, describe, expect, it } from "vitest";
import useTopicsSeen, { markTopicsSeen } from "./useTopicsSeen";

describe("useTopicsSeen", () => {
  beforeEach(() => localStorage.clear());

  it("is not seen at first", () => {
    expect(renderHook(() => useTopicsSeen("p1")).result.current).toBe(false);
  });

  it("remembers the seen map per project, across hooks", () => {
    const badge = renderHook(() => useTopicsSeen("p1"));
    const other = renderHook(() => useTopicsSeen("p2"));
    act(() => markTopicsSeen("p1"));
    expect(badge.result.current).toBe(true);
    expect(other.result.current).toBe(false);
    expect(localStorage.getItem("topics-seen:p1")).not.toBeNull();
  });
});

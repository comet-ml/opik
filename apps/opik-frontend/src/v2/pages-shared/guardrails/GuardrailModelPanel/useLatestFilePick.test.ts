import { act, renderHook } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";

import useLatestFilePick from "./useLatestFilePick";

const mocks = vi.hoisted(() => ({
  pending: [] as ((result: { file?: File; errors?: string[] }) => void)[],
}));

vi.mock("@/lib/guardrail-models", () => ({
  validateTrainingDatasetFile: () =>
    new Promise((resolve) => mocks.pending.push(resolve)),
}));

describe("useLatestFilePick", () => {
  it("applies only the latest pick when an earlier one finishes validating after it", async () => {
    const apply = vi.fn();
    const { result } = renderHook(() => useLatestFilePick(apply, true));
    const first = new File(["a"], "first.jsonl");
    const second = new File(["b"], "second.jsonl");

    act(() => {
      result.current.handleFileSelect(first);
      result.current.handleFileSelect(second);
    });
    await act(async () => mocks.pending[1]({ file: second }));
    await act(async () => mocks.pending[0]({ file: first }));

    expect(apply).toHaveBeenLastCalledWith({ file: second });
    expect(apply).not.toHaveBeenCalledWith({ file: first });
    expect(result.current.isValidating).toBe(false);
  });

  it("drops a pick still being checked when the form closes and reopens", async () => {
    const apply = vi.fn();
    const { result, rerender } = renderHook(
      ({ open }) => useLatestFilePick(apply, open),
      { initialProps: { open: true } },
    );
    const picked = new File(["a"], "closed-on.jsonl");

    act(() => {
      result.current.handleFileSelect(picked);
    });
    rerender({ open: false });
    rerender({ open: true });
    await act(async () => mocks.pending.at(-1)!({ file: picked }));

    expect(apply).not.toHaveBeenCalledWith({ file: picked });
    expect(result.current.isValidating).toBe(false);
  });
});

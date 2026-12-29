import React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { act, renderHook, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import api from "@/api/api";
import { EXAMPLE_PROMPT, EXAMPLE_RUNS } from "@/integrations/example-runs";
import useLogExampleRunMutation, {
  buildExampleRunLogs,
} from "./useLogExampleRunMutation";

const wrapper = ({ children }: { children: React.ReactNode }) => (
  <QueryClientProvider client={new QueryClient()}>
    {children}
  </QueryClientProvider>
);

const post = vi.spyOn(api, "post");

describe("buildExampleRunLogs", () => {
  it.each(Object.values(EXAMPLE_RUNS))(
    "should build a marked trace with one LLM span for $integrationId",
    (exampleRun) => {
      const { trace, span } = buildExampleRunLogs(exampleRun, "my-project");

      for (const log of [trace, span]) {
        expect(log).toMatchObject({
          project_name: "my-project",
          input: { messages: [{ role: "user", content: EXAMPLE_PROMPT }] },
          metadata: { created_from: "opik_onboarding_example" },
          source: "sdk",
        });
        expect(log.tags).toContain("example");
        expect(JSON.stringify(log.output)).toContain(exampleRun.answer);
      }
      expect(span).toMatchObject({
        trace_id: trace.id,
        type: "llm",
        model: exampleRun.model,
        provider: exampleRun.provider,
      });
    },
  );

  it("should give the trace and the span the recorded duration, ending now", () => {
    const now = new Date("2026-01-01T00:00:10.000Z");
    vi.useFakeTimers({ now });
    const { trace, span } = buildExampleRunLogs(
      { ...EXAMPLE_RUNS.openai, durationMs: 1234 },
      "p",
    );
    vi.useRealTimers();

    for (const log of [trace, span]) {
      expect(log.start_time).toBe("2026-01-01T00:00:08.766Z");
      expect(log.end_time).toBe(now.toISOString());
    }
  });

  it("should send nothing the backend could price", () => {
    const { trace, span } = buildExampleRunLogs(EXAMPLE_RUNS.openai, "p");

    for (const log of [trace, span]) {
      expect(log).not.toHaveProperty("usage");
      expect(log).not.toHaveProperty("total_estimated_cost");
      expect(log.metadata).not.toHaveProperty("cost");
    }
  });
});

describe("useLogExampleRunMutation", () => {
  beforeEach(() => {
    post.mockReset();
  });

  it("should save the trace, then the span", async () => {
    post.mockResolvedValue({ data: undefined });
    const logs = buildExampleRunLogs(EXAMPLE_RUNS.openai, "my-project");
    const { result } = renderHook(() => useLogExampleRunMutation(), {
      wrapper,
    });

    act(() => result.current.mutate(logs));

    await waitFor(() => expect(result.current.isSuccess).toBe(true));
    expect(post.mock.calls).toEqual([
      ["/v1/private/traces/batch", { traces: [logs.trace] }],
      ["/v1/private/spans/batch", { spans: [logs.span] }],
    ]);
  });

  it("should fail when the span is not saved", async () => {
    post
      .mockResolvedValueOnce({ data: undefined })
      .mockRejectedValueOnce(new Error("Network Error"));
    const { result } = renderHook(() => useLogExampleRunMutation(), {
      wrapper,
    });

    act(() =>
      result.current.mutate(buildExampleRunLogs(EXAMPLE_RUNS.openai, "p")),
    );

    await waitFor(() => expect(result.current.isError).toBe(true));
    expect(result.current.isSuccess).toBe(false);
  });

  it("should report the result even if the caller unmounts first", async () => {
    post.mockResolvedValue({ data: undefined });
    const onFinish = vi.fn();
    const { result, unmount } = renderHook(
      () => useLogExampleRunMutation({ onFinish }),
      { wrapper },
    );

    act(() =>
      result.current.mutate(buildExampleRunLogs(EXAMPLE_RUNS.openai, "p")),
    );
    unmount();

    await waitFor(() => expect(onFinish).toHaveBeenCalledWith("saved"));
  });
});

import { describe, expect, it } from "vitest";
import { QueryClient, QueryKey, QueryObserver } from "@tanstack/react-query";
import { TRACES_KEY } from "@/api/api";
import { FEEDBACK_SCORE_TYPE } from "@/types/traces";
import { generateUpdateMutation, setTracesCache } from "@/lib/feedback-scores";

// setTracesCache only touches active (enabled, observed) queries
const observe = (queryClient: QueryClient, queryKey: QueryKey) =>
  new QueryObserver(queryClient, {
    queryKey,
    queryFn: () => new Promise(() => {}),
    staleTime: Infinity,
  }).subscribe(() => {});

describe("setTracesCache", () => {
  it("updates the traces list and leaves other [TRACES_KEY] queries alone", async () => {
    const queryClient = new QueryClient();
    const listKey = [TRACES_KEY, { projectId: "p" }];
    const unloadedListKey = [TRACES_KEY, { projectId: "q" }];
    const existsKey = [TRACES_KEY, { projectId: "p" }, "exists"];
    const onboardingKey = [TRACES_KEY, "onboarding-count", "traces", {}];
    queryClient.setQueryData(listKey, { content: [{ id: "t1" }], total: 1 });
    queryClient.setQueryData(existsKey, { exists: true });
    queryClient.setQueryData(onboardingKey, 3);
    const unsubscribers = [
      listKey,
      unloadedListKey,
      existsKey,
      onboardingKey,
    ].map((queryKey) => observe(queryClient, queryKey));

    await setTracesCache(
      queryClient,
      { traceId: "t1" },
      generateUpdateMutation({
        name: "User feedback",
        value: 1,
        source: FEEDBACK_SCORE_TYPE.ui,
      }),
    );

    expect(queryClient.getQueryData(listKey)).toMatchObject({
      content: [{ id: "t1", feedback_scores: [{ value: 1 }] }],
    });
    expect(queryClient.getQueryData(unloadedListKey)).toBeUndefined();
    expect(queryClient.getQueryData(existsKey)).toEqual({ exists: true });
    expect(queryClient.getQueryData(onboardingKey)).toBe(3);
    unsubscribers.forEach((unsubscribe) => unsubscribe());
  });
});

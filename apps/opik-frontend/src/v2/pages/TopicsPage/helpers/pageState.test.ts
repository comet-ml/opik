import { describe, expect, it } from "vitest";
import { PROJECT_TOPICS_STATUS, TOPICS_ATTEMPT_STATUS } from "@/types/topics";
import {
  COLLECTING_TOPICS,
  makeFirstBuildTopics,
  makeProjectTopics,
  makeTopic,
} from "@/v2/pages/TopicsPage/__fixtures__/topics";
import {
  getTopicsPageState,
  hasTopicsMap,
  TOPICS_PAGE_STATE,
} from "./pageState";

const ready = makeProjectTopics();

describe("getTopicsPageState", () => {
  it.each([
    ["loading", undefined, undefined, true, TOPICS_PAGE_STATE.loading],
    ["a 404", undefined, 404, false, TOPICS_PAGE_STATE.notFound],
    ["a 404 over cached topics", ready, 404, false, TOPICS_PAGE_STATE.notFound],
    ["a failed first read", undefined, 500, false, TOPICS_PAGE_STATE.loadError],
    ["a failed refetch", ready, 500, false, TOPICS_PAGE_STATE.ready],
    [
      "a too-large project",
      makeProjectTopics({ status: PROJECT_TOPICS_STATUS.too_large }),
      undefined,
      false,
      TOPICS_PAGE_STATE.tooLarge,
    ],
    [
      "a project under the threshold",
      COLLECTING_TOPICS,
      undefined,
      false,
      TOPICS_PAGE_STATE.collecting,
    ],
    [
      "a failed first build",
      makeFirstBuildTopics(TOPICS_ATTEMPT_STATUS.failed),
      undefined,
      false,
      TOPICS_PAGE_STATE.firstRun,
    ],
    [
      "a ready project under 100 traces",
      makeProjectTopics({ total_traces: 70 }),
      undefined,
      false,
      TOPICS_PAGE_STATE.ready,
    ],
    [
      "a ready project whose topics had no traces",
      makeProjectTopics({ topics: [makeTopic({ count: 0 })] }),
      undefined,
      false,
      TOPICS_PAGE_STATE.emptyWindow,
    ],
    ["a ready project", ready, undefined, false, TOPICS_PAGE_STATE.ready],
  ] as const)("is %s", (_, data, httpStatus, isPending, state) => {
    expect(getTopicsPageState(data, httpStatus, isPending).state).toBe(state);
  });
});

describe("hasTopicsMap", () => {
  it("is true only when the page shows the map", () => {
    expect(hasTopicsMap(ready)).toBe(true);
    expect(
      hasTopicsMap(makeProjectTopics({ topics: [makeTopic({ count: 0 })] })),
    ).toBe(false);
    expect(hasTopicsMap(COLLECTING_TOPICS)).toBe(false);
    expect(hasTopicsMap(undefined)).toBe(false);
  });
});

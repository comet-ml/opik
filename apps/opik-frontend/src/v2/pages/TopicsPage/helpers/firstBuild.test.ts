import { describe, expect, it } from "vitest";
import {
  PROJECT_TOPICS_STATUS,
  ProjectTopics,
  TOPICS_ATTEMPT_STATUS,
} from "@/types/topics";
import {
  COLLECTING_TOPICS,
  makeFirstBuildTopics,
  makeProjectTopics,
} from "@/v2/pages/TopicsPage/__fixtures__/topics";
import {
  FIRST_BUILD,
  getFirstBuild,
  getFirstBuildRefetchInterval,
} from "./firstBuild";

const SAVED_RUN = { last_run_at: "2026-11-04T02:00:00Z" };

const CASES: [
  string,
  ProjectTopics | undefined,
  FIRST_BUILD | null,
  number | false,
][] = [
  [
    "under the trace threshold",
    COLLECTING_TOPICS,
    FIRST_BUILD.collecting,
    300_000,
  ],
  [
    "queued for its first build",
    makeFirstBuildTopics(),
    FIRST_BUILD.collecting,
    60_000,
  ],
  [
    "building its first topics",
    makeFirstBuildTopics(TOPICS_ATTEMPT_STATUS.running),
    FIRST_BUILD.building,
    60_000,
  ],
  [
    "after a failed first build",
    makeFirstBuildTopics(TOPICS_ATTEMPT_STATUS.failed),
    FIRST_BUILD.failed,
    60_000,
  ],
  [
    "after a run saved no topics",
    { ...makeFirstBuildTopics(), ...SAVED_RUN },
    FIRST_BUILD.noTopics,
    false,
  ],
  [
    "after a run saved no topics, under the threshold now",
    { ...COLLECTING_TOPICS, ...SAVED_RUN },
    FIRST_BUILD.noTopics,
    false,
  ],
  [
    "after a later build failed",
    { ...makeFirstBuildTopics(TOPICS_ATTEMPT_STATUS.failed), ...SAVED_RUN },
    FIRST_BUILD.failed,
    60_000,
  ],
  [
    "while a later build runs",
    { ...makeFirstBuildTopics(TOPICS_ATTEMPT_STATUS.running), ...SAVED_RUN },
    FIRST_BUILD.building,
    60_000,
  ],
  ["once the topics are ready", makeProjectTopics(), null, false],
  [
    "for a workspace not opted in",
    makeProjectTopics({ status: PROJECT_TOPICS_STATUS.disabled }),
    null,
    false,
  ],
  ["before the first answer", undefined, null, false],
];

describe("getFirstBuild and getFirstBuildRefetchInterval", () => {
  it.each(CASES)("%s", (_, data, firstBuild, interval) => {
    expect(getFirstBuild(data)).toBe(firstBuild);
    expect(getFirstBuildRefetchInterval(data)).toBe(interval);
  });
});

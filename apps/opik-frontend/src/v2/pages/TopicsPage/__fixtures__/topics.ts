import dayjs from "dayjs";
import {
  PROJECT_TOPICS_STATUS,
  ProjectTopics,
  TOPICS_ATTEMPT_STATUS,
  TopicDayCount,
  TopicStats,
} from "@/types/topics";

// Test data in the read API's shape: one topic per call, and a ready project around them.

const TODAY = "2026-11-04";

// A 30-day series ending today, as the API sends it. `counts` are the last days' counts, oldest first, today last;
// the days before them are 0.
export const makeSeries = (counts: number[], today = TODAY): TopicDayCount[] =>
  Array.from({ length: 30 }, (_, i) => ({
    day: dayjs(today)
      .subtract(29 - i, "day")
      .format("YYYY-MM-DD"),
    count: counts[counts.length - 30 + i] ?? 0,
  }));

// Oct 21 – 27: 50 traces. Oct 28 – Nov 03: 60 traces, 20% more. Today, Nov 04, so far: 10.
export const DEFAULT_SERIES_COUNTS = [
  6, 7, 8, 7, 8, 7, 7, 8, 9, 8, 9, 9, 8, 9, 10,
];

export const makeTopic = (overrides: Partial<TopicStats> = {}): TopicStats => ({
  id: "t1",
  name: "Plan a garden layout",
  definition: "Requests to plan the layout of a garden.",
  born: "2026-10-20",
  is_new: false,
  count: 120,
  share: 0.3,
  rank: 1,
  series: makeSeries(DEFAULT_SERIES_COUNTS),
  ...overrides,
});

export const makeProjectTopics = (
  overrides: Partial<ProjectTopics> = {},
): ProjectTopics => ({
  status: PROJECT_TOPICS_STATUS.ready,
  today: "2026-11-04",
  window_from: "2026-10-06",
  last_run_at: "2026-11-04T02:00:00Z",
  total_traces: 400,
  labelled_from: "2026-10-06",
  topics: [
    makeTopic(),
    makeTopic({
      id: "t2",
      name: "Translate a recipe",
      count: 80,
      share: 0.2,
      rank: 2,
    }),
  ],
  ...overrides,
});

export const COLLECTING_TOPICS: ProjectTopics = {
  status: PROJECT_TOPICS_STATUS.collecting,
  today: "2026-11-04",
  window_from: "2026-10-06",
  vectors_in_window: 35,
  min_vectors: 100,
  topics: [],
};

// Past the trace threshold with no run saved: the first build is queued, or running or failed with an attempt.
export const makeFirstBuildTopics = (
  attempt?: TOPICS_ATTEMPT_STATUS,
): ProjectTopics => ({
  ...COLLECTING_TOPICS,
  vectors_in_window: 130,
  attempt: attempt ? { status: attempt } : undefined,
});

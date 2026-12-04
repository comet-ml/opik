import { describe, expect, it } from "vitest";
import { makeTopic } from "@/v2/pages/TopicsPage/__fixtures__/topics";
import { TOPICS_SORT } from "@/v2/pages/TopicsPage/constants";
import { sortTopics } from "./sortTopics";
import { NO_CHANGE_REASON, TopicTrend } from "./trend";

const ids = (topics: { id: string }[]) => topics.map((topic) => topic.id);

const trend = (sharePoints: number | null): TopicTrend => ({
  sharePoints,
  noChange: sharePoints === null ? NO_CHANGE_REASON.tooYoung : null,
});

describe("sortTopics", () => {
  it("orders by rank for volume", () => {
    const topics = [
      makeTopic({ id: "b", rank: 2 }),
      makeTopic({ id: "c", rank: 3 }),
      makeTopic({ id: "a", rank: 1 }),
    ];
    expect(ids(sortTopics(topics, TOPICS_SORT.volume))).toEqual([
      "a",
      "b",
      "c",
    ]);
  });

  it("orders by the weekly change in points for growth, topics with no change last by rank", () => {
    const topics = [
      makeTopic({ id: "young", rank: 1 }),
      makeTopic({ id: "slow", rank: 2 }),
      makeTopic({ id: "fast", rank: 3 }),
      makeTopic({ id: "new", rank: 4 }),
      makeTopic({ id: "falling", rank: 5 }),
    ];
    const trends = {
      young: trend(null),
      slow: trend(1.5),
      fast: trend(12),
      new: trend(null),
      falling: trend(-4),
    };
    expect(ids(sortTopics(topics, TOPICS_SORT.growth, trends))).toEqual([
      "fast",
      "slow",
      "falling",
      "young",
      "new",
    ]);
  });

  it("breaks growth ties by rank and falls back to volume with no trends", () => {
    const topics = [makeTopic({ id: "b", rank: 2 }), makeTopic({ id: "a" })];
    expect(
      ids(sortTopics(topics, TOPICS_SORT.growth, { a: trend(3), b: trend(3) })),
    ).toEqual(["a", "b"]);
    expect(ids(sortTopics(topics, TOPICS_SORT.growth))).toEqual(["a", "b"]);
  });

  it("orders by first seen, newest first, and the same day by rank", () => {
    const topics = [
      makeTopic({ id: "old", rank: 1, born: "2026-09-01" }),
      makeTopic({ id: "mid-b", rank: 3, born: "2026-10-12" }),
      makeTopic({ id: "newest", rank: 4, born: "2026-11-02" }),
      makeTopic({ id: "mid-a", rank: 2, born: "2026-10-12" }),
    ];
    expect(ids(sortTopics(topics, TOPICS_SORT.firstSeen))).toEqual([
      "newest",
      "mid-a",
      "mid-b",
      "old",
    ]);
  });
});

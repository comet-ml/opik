import { describe, expect, it } from "vitest";
import { PROJECT_TOPICS_STATUS, ProjectTopics } from "@/types/topics";
import {
  getTopicChipEmptyMessage,
  getTopicChipOptions,
  getTopicFilterIds,
} from "./topicChipOptions";

describe("getTopicChipOptions", () => {
  it("lists the topics by rank, filtering by topic id, then No topic with the all-zeros id", () => {
    expect(
      getTopicChipOptions([
        { id: "t2", name: "Recipe translations", rank: 2 },
        { id: "t1", name: "Garden layouts", rank: 1 },
      ]),
    ).toEqual([
      { label: "Garden layouts", value: "t1" },
      { label: "Recipe translations", value: "t2" },
      { label: "No topic", value: "00000000-0000-0000-0000-000000000000" },
    ]);
  });
});

describe("getTopicChipEmptyMessage", () => {
  const ready = { status: PROJECT_TOPICS_STATUS.ready } as ProjectTopics;
  const tooLarge = { status: PROJECT_TOPICS_STATUS.too_large } as ProjectTopics;

  it.each([
    ["loading", { isLoading: true, isError: false }, "Loading topics…"],
    ["failed", { isLoading: false, isError: true }, "Couldn't load topics"],
    ["not requested", { isLoading: false, isError: false }, undefined],
    [
      "too large",
      { data: tooLarge, isLoading: false, isError: false },
      "Too many traces to list topics",
    ],
    [
      "loaded",
      { data: ready, isLoading: false, isError: false },
      "No topics yet",
    ],
  ])("%s", (_, state, message) => {
    expect(getTopicChipEmptyMessage(state)).toBe(message);
  });
});

describe("getTopicFilterIds", () => {
  it("returns the topic ids and skips values that are not filters", () => {
    expect(
      getTopicFilterIds([
        null,
        "text",
        { field: "name", value: "x" },
        { field: "topic_id", value: "t1" },
        { field: "topic_id", value: "t1" },
      ]),
    ).toEqual(["t1"]);
  });

  it("returns no ids when the value is not a list", () => {
    expect(getTopicFilterIds(null)).toEqual([]);
    expect(getTopicFilterIds({ field: "topic_id", value: "t1" })).toEqual([]);
  });
});

describe("getTopicChipOptions for a missing topic id", () => {
  it("uses the missing label when given, else the id", () => {
    const topics = [{ id: "t1", name: "Garden layouts", rank: 1 }];
    expect(
      getTopicChipOptions(topics, ["gone"], "Removed topic").at(-1),
    ).toEqual({ label: "Removed topic", value: "gone" });
    expect(getTopicChipOptions(topics, ["gone"]).at(-1)).toEqual({
      label: "gone",
      value: "gone",
    });
  });
});

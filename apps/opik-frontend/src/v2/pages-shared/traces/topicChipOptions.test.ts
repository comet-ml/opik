import { describe, expect, it } from "vitest";
import { PROJECT_TOPICS_STATUS, ProjectTopics } from "@/types/topics";
import {
  getTopicChipEmptyMessage,
  getTopicChipOptions,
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

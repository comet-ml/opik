import { describe, expect, it } from "vitest";
import { getTopicChipOptions } from "./topicChipOptions";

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

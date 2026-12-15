import { describe, expect, it } from "vitest";
import { makeTopic } from "@/v2/pages/TopicsPage/__fixtures__/topics";
import { pickSelectedTopic } from "./selection";

const topics = [
  makeTopic({ id: "b", rank: 2 }),
  makeTopic({ id: "a", rank: 1 }),
  makeTopic({ id: "c", rank: 3 }),
];

describe("pickSelectedTopic", () => {
  it("picks the first by rank when the URL topic is not on the map", () => {
    expect(pickSelectedTopic(topics, "gone")?.id).toBe("a");
  });

  it("picks nothing when the map is empty", () => {
    expect(pickSelectedTopic([], "a")).toBeUndefined();
  });
});

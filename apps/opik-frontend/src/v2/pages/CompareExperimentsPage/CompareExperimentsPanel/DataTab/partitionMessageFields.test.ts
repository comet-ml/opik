import { describe, it, expect } from "vitest";
import { partitionMessageFields } from "./partitionMessageFields";

describe("partitionMessageFields", () => {
  describe("mixed selections", () => {
    it("keeps scalar columns selected alongside a conversation", () => {
      const actual = partitionMessageFields({
        messages: [{ role: "user", content: "How do I cancel?" }],
        expected_answer: "Full refund",
        difficulty: 3,
      });

      expect(actual).toEqual({
        messageData: {
          messages: [{ role: "user", content: "How do I cancel?" }],
        },
        remainingData: { expected_answer: "Full refund", difficulty: 3 },
        remainingHasMessages: false,
      });
    });

    it("keeps an object column that is not a conversation", () => {
      const { messageData, remainingData } = partitionMessageFields({
        messages: [{ role: "system", content: "Be terse." }],
        metadata: { source: "import", rows: 2 },
      });

      expect(Object.keys(messageData)).toEqual(["messages"]);
      expect(remainingData).toEqual({
        metadata: { source: "import", rows: 2 },
      });
    });
  });

  describe("several conversation columns", () => {
    it("keeps a conversation column of another format as data instead of dropping it", () => {
      const contents = [{ role: "user", parts: [{ text: "Hi from Gemini" }] }];
      const actual = partitionMessageFields({
        messages: [{ role: "user", content: [{ text: "Hi from Bedrock" }] }],
        contents,
        difficulty: 3,
      });

      expect(actual).toEqual({
        messageData: {
          messages: [{ role: "user", content: [{ text: "Hi from Bedrock" }] }],
        },
        remainingData: { contents, difficulty: 3 },
        remainingHasMessages: true,
      });
    });
  });

  describe("single-sided selections", () => {
    it("reports no message data for plain columns", () => {
      const data = { question: "How do I cancel?", expected: "Full refund" };
      const { messageData, remainingData } = partitionMessageFields(data);

      expect(messageData).toEqual({});
      expect(remainingData).toEqual(data);
    });

    it("keeps a text column named like a Gemini request as data", () => {
      const rows = [
        { contents: "Shopping list" },
        { contents: ["milk", "eggs"] },
      ];

      expect(rows.map((row) => partitionMessageFields(row))).toEqual(
        rows.map((row) => ({
          messageData: {},
          remainingData: row,
          remainingHasMessages: false,
        })),
      );
    });

    it("reports no remaining data when every column is a conversation", () => {
      const { messageData, remainingData } = partitionMessageFields({
        messages: [{ role: "user", content: "Hello" }],
      });

      expect(Object.keys(messageData)).toEqual(["messages"]);
      expect(remainingData).toEqual({});
    });
  });

  describe("edge cases", () => {
    it("handles undefined input", () => {
      expect(partitionMessageFields(undefined)).toEqual({
        messageData: {},
        remainingData: {},
        remainingHasMessages: false,
      });
    });

    it("handles an empty selection", () => {
      expect(partitionMessageFields({})).toEqual({
        messageData: {},
        remainingData: {},
        remainingHasMessages: false,
      });
    });

    it("treats null, empty string, and zero as remaining data", () => {
      const data = { a: null, b: "", c: 0 };
      const { messageData, remainingData } = partitionMessageFields(data);

      expect(messageData).toEqual({});
      expect(remainingData).toEqual(data);
    });
  });
});

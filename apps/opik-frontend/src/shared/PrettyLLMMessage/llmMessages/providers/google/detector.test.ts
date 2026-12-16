import { describe, it, expect } from "vitest";
import { detectGoogleFormat } from "./detector";

describe("detectGoogleFormat", () => {
  describe("Input formats", () => {
    it("should detect contents given as a string", () => {
      expect(
        detectGoogleFormat(
          { contents: "Why is the sky blue?", config: { temperature: 0.2 } },
          { fieldType: "input" },
        ),
      ).toBe(true);
    });

    it("should detect a list of Contents in snake_case and camelCase", () => {
      expect(
        detectGoogleFormat(
          {
            contents: [
              { role: "user", parts: [{ text: "Hi" }] },
              { role: "model", parts: [{ text: "Hello" }] },
              {
                role: "user",
                parts: [
                  {
                    inline_data: {
                      mime_type: "image/png",
                      data: "iVBORw0KGgo=",
                    },
                  },
                ],
              },
            ],
          },
          { fieldType: "input" },
        ),
      ).toBe(true);
      expect(
        detectGoogleFormat(
          {
            contents: [
              {
                role: "user",
                parts: [{ functionResponse: { name: "f", response: {} } }],
              },
            ],
          },
          { fieldType: "input" },
        ),
      ).toBe(true);
    });

    it("should detect a list of strings and Parts", () => {
      expect(
        detectGoogleFormat(
          {
            contents: [
              "Describe this image",
              {
                file_data: { file_uri: "gs://b/a.png", mime_type: "image/png" },
              },
            ],
          },
          { fieldType: "input" },
        ),
      ).toBe(true);
    });

    it("should not detect other inputs", () => {
      expect(
        detectGoogleFormat(
          { messages: [{ role: "user", content: "Hi" }] },
          { fieldType: "input" },
        ),
      ).toBe(false);
      expect(
        detectGoogleFormat(
          {
            contents: [
              { role: "user", parts: [{ type: "text", content: "x" }] },
            ],
          },
          { fieldType: "input" },
        ),
      ).toBe(false);
      expect(detectGoogleFormat({ contents: "" }, { fieldType: "input" })).toBe(
        false,
      );
    });

    it("should leave plain text contents without other request keys to the other formats", () => {
      expect(
        detectGoogleFormat(
          { path: "notes.txt", contents: "Shopping list" },
          { fieldType: "input" },
        ),
      ).toBe(false);
      expect(
        detectGoogleFormat(
          { contents: "Shopping list" },
          { fieldType: "input" },
        ),
      ).toBe(false);
      expect(
        detectGoogleFormat(
          { model: "gemini-2.5-flash", contents: ["Hi", "there"], tags: [] },
          { fieldType: "input" },
        ),
      ).toBe(false);
    });
  });

  describe("Output formats", () => {
    it("should detect candidates", () => {
      expect(
        detectGoogleFormat(
          {
            candidates: [
              {
                content: { role: "model", parts: [{ text: "Blue light." }] },
                finish_reason: "STOP",
              },
            ],
          },
          { fieldType: "output" },
        ),
      ).toBe(true);
    });

    it("should detect a candidate blocked by safety filters", () => {
      expect(
        detectGoogleFormat(
          { candidates: [{ finishReason: "SAFETY" }] },
          { fieldType: "output" },
        ),
      ).toBe(true);
      expect(
        detectGoogleFormat(
          { candidates: [{ content: null, finish_reason: "SAFETY" }] },
          { fieldType: "output" },
        ),
      ).toBe(true);
    });

    it("should not detect other outputs", () => {
      expect(
        detectGoogleFormat(
          { choices: [{ message: { role: "assistant", content: "Hi" } }] },
          { fieldType: "output" },
        ),
      ).toBe(false);
      expect(
        detectGoogleFormat({ candidates: [] }, { fieldType: "output" }),
      ).toBe(false);
    });
  });
});

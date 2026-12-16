import { describe, it, expect } from "vitest";
import { mapGoogleMessages } from "./mapper";
import { codeBlock, formatJson, textBlock, thinkingBlock } from "../blocks";

describe("mapGoogleMessages", () => {
  describe("Input formats", () => {
    it("should map string contents to one user message", () => {
      const result = mapGoogleMessages(
        { model: "gemini-2.5-flash", contents: "Why is the sky blue?" },
        { fieldType: "input" },
      );

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].role).toBe("user");
      const block = result.messages[0].blocks[0];
      expect(block.blockType === "text" && block.props.children).toBe(
        "Why is the sky blue?",
      );
    });

    it("should put the system instruction first and map model turns to assistant", () => {
      const result = mapGoogleMessages(
        {
          contents: [
            { role: "user", parts: [{ text: "Hi" }] },
            { role: "model", parts: [{ text: "Hello" }] },
          ],
          config: { system_instruction: "You are a pirate." },
        },
        { fieldType: "input" },
      );

      expect(result.messages.map((m) => [m.id, m.role])).toEqual([
        ["input-0", "system"],
        ["input-1", "user"],
        ["input-2", "assistant"],
      ]);
    });

    it("should read camelCase fields", () => {
      const result = mapGoogleMessages(
        {
          systemInstruction: { parts: [{ text: "Be brief." }] },
          contents: [
            {
              role: "user",
              parts: [
                { inlineData: { mimeType: "image/jpeg", data: "/9j/4AAQ" } },
              ],
            },
            {
              role: "model",
              parts: [
                {
                  functionCall: {
                    name: "get_weather",
                    args: { city: "Paris" },
                  },
                },
              ],
            },
            {
              role: "user",
              parts: [
                {
                  functionResponse: {
                    name: "get_weather",
                    response: { forecast: "rain" },
                  },
                },
              ],
            },
          ],
        },
        { fieldType: "input" },
      );

      expect(result.messages.map((m) => m.role)).toEqual([
        "system",
        "user",
        "assistant",
        "tool",
      ]);
      const image = result.messages[1].blocks[0];
      expect(image.blockType === "image" && image.props).toEqual({
        images: [{ url: "data:image/jpeg;base64,/9j/4AAQ", name: "image 1" }],
      });
      const call = result.messages[2].blocks[0];
      expect(call.blockType === "code" && call.props).toEqual({
        code: JSON.stringify({ city: "Paris" }, null, 2),
        label: "get_weather",
      });
      const response = result.messages[3].blocks[0];
      expect(response.blockType === "code" && response.props).toEqual({
        code: JSON.stringify({ forecast: "rain" }, null, 2),
        label: "get_weather",
      });
    });

    it("should group strings and Parts into one user turn", () => {
      const result = mapGoogleMessages(
        {
          contents: [
            "Describe this image",
            {
              file_data: {
                file_uri: "gs://bucket/cat.png",
                mime_type: "image/png",
              },
            },
          ],
        },
        { fieldType: "input" },
      );

      expect(result.messages).toHaveLength(1);
      const [text, file] = result.messages[0].blocks;
      expect(text.blockType).toBe("text");
      expect(file.blockType === "code" && file.props.label).toBe("File");
    });
  });

  describe("Part types", () => {
    it("should show a thought part as thinking, apart from the answer", () => {
      const result = mapGoogleMessages(
        {
          candidates: [
            {
              content: {
                role: "model",
                parts: [
                  { text: "The sky scatters blue light.", thought: true },
                  { text: "Rayleigh scattering." },
                ],
              },
            },
          ],
        },
        { fieldType: "output" },
      );

      expect(result.messages[0].blocks).toEqual([
        thinkingBlock("The sky scatters blue light."),
        textBlock("Rayleigh scattering.", "assistant"),
      ]);
    });

    it("should show code execution, non-media inline data and unknown parts as code", () => {
      const result = mapGoogleMessages(
        {
          contents: [
            {
              role: "model",
              parts: [
                { executable_code: { language: "PYTHON", code: "print(1)" } },
                { code_execution_result: { outcome: "OK", output: "1" } },
                {
                  inline_data: {
                    mime_type: "application/pdf",
                    data: "JVBERi0x",
                  },
                },
                { function_call: "get_weather" },
              ],
            },
          ],
        },
        { fieldType: "input" },
      );

      expect(result.messages[0].blocks).toEqual([
        codeBlock("print(1)", "Executable code"),
        codeBlock("1", "Code execution result"),
        codeBlock(formatJson({ mime_type: "application/pdf" }), "Inline data"),
        codeBlock(formatJson({ function_call: "get_weather" }), "Part"),
      ]);
    });
  });

  describe("Output formats", () => {
    it("should map each candidate with its finish reason and the usage", () => {
      const result = mapGoogleMessages(
        {
          candidates: [
            {
              content: { role: "model", parts: [{ text: "Blue light." }] },
              finish_reason: "STOP",
            },
          ],
          usage_metadata: {
            prompt_token_count: 8,
            candidates_token_count: 3,
            total_token_count: 11,
          },
        },
        { fieldType: "output" },
      );

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].id).toBe("output-0");
      expect(result.messages[0].role).toBe("assistant");
      expect(result.messages[0].finishReason).toBe("STOP");
      expect(result.usage).toEqual({
        prompt_tokens: 8,
        completion_tokens: 3,
        total_tokens: 11,
      });
    });

    it("should keep a candidate blocked by safety filters, with its finish reason", () => {
      const result = mapGoogleMessages(
        { candidates: [{ finishReason: "SAFETY" }] },
        { fieldType: "output" },
      );

      expect(result.messages).toEqual([
        {
          id: "output-0",
          role: "assistant",
          blocks: [],
          finishReason: "SAFETY",
        },
      ]);
      expect(result.usage).toBeUndefined();
    });
  });
});

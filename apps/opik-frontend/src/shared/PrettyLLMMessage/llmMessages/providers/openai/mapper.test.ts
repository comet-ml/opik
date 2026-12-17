import { describe, it, expect } from "vitest";
import { processInputDataInternal } from "@/lib/images";
import PrettyLLMMessage from "@/shared/PrettyLLMMessage";
import { mapOpenAIMessages } from "./mapper";

describe("mapOpenAIMessages", () => {
  describe("Input formats", () => {
    it("should map standard OpenAI input format", () => {
      const data = {
        messages: [
          { role: "user", content: "Hello" },
          { role: "assistant", content: "Hi there!" },
        ],
      };
      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(result.messages).toHaveLength(2);
      expect(result.messages[0].role).toBe("user");
      expect(result.messages[0].blocks).toHaveLength(1);
      expect(result.messages[0].blocks[0].blockType).toBe("text");
      expect(result.messages[1].role).toBe("assistant");
    });

    it("should map direct array format", () => {
      const data = [
        { role: "user", content: "Hello" },
        { role: "assistant", content: "Hi there!" },
      ];
      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(result.messages).toHaveLength(2);
      expect(result.messages[0].role).toBe("user");
      expect(result.messages[0].blocks[0].blockType).toBe("text");
    });

    it("should map custom input format with text field", () => {
      const data = {
        input: [
          {
            role: "system",
            text: "You are a helpful assistant",
            files: [],
          },
          {
            role: "user",
            text: "What is 2+2?",
            files: [],
          },
        ],
      };
      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(result.messages).toHaveLength(2);
      expect(result.messages[0].role).toBe("system");
      expect(result.messages[0].blocks[0].blockType).toBe("text");
      if (result.messages[0].blocks[0].blockType === "text") {
        expect(result.messages[0].blocks[0].props.children).toBe(
          "You are a helpful assistant",
        );
      }
      expect(result.messages[1].role).toBe("user");
      if (result.messages[1].blocks[0].blockType === "text") {
        expect(result.messages[1].blocks[0].props.children).toBe(
          "What is 2+2?",
        );
      }
    });

    it("should map the custom input when the messages are not valid OpenAI messages", () => {
      const data = {
        input: [{ role: "user", text: "What is 2+2?", files: [] }],
        messages: [{ role: "narrator", content: "Not an OpenAI message" }],
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(result).toEqual({
        messages: [
          {
            id: "input-0",
            role: "user",
            label: undefined,
            blocks: [
              {
                blockType: "text",
                component: PrettyLLMMessage.TextBlock,
                props: {
                  children: "What is 2+2?",
                  role: "user",
                  showMoreButton: true,
                },
              },
            ],
          },
        ],
      });
    });

    it("should handle multimodal content in custom input format", () => {
      const data = {
        input: [
          {
            role: "user",
            text: [
              { type: "text", text: "What's in this image?" },
              {
                type: "image_url",
                image_url: { url: "https://example.com/image.jpg" },
              },
            ],
            files: [],
          },
        ],
      };
      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].blocks).toHaveLength(2);
      expect(result.messages[0].blocks[0].blockType).toBe("text");
      expect(result.messages[0].blocks[1].blockType).toBe("image");
    });
  });

  describe("Output formats", () => {
    it("should map standard OpenAI output format", () => {
      const data = {
        choices: [
          {
            message: { role: "assistant", content: "Hello!" },
            index: 0,
          },
        ],
      };
      const result = mapOpenAIMessages(data, { fieldType: "output" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].role).toBe("assistant");
      expect(result.messages[0].blocks[0].blockType).toBe("text");
      if (result.messages[0].blocks[0].blockType === "text") {
        expect(result.messages[0].blocks[0].props.children).toBe("Hello!");
      }
    });

    it("should map standard OpenAI output format with usage and finish_reason", () => {
      const data = {
        choices: [
          {
            message: { role: "assistant", content: "Hello!" },
            index: 0,
            finish_reason: "stop",
          },
        ],
        usage: {
          prompt_tokens: 10,
          completion_tokens: 5,
          total_tokens: 15,
        },
      };
      const result = mapOpenAIMessages(data, { fieldType: "output" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].role).toBe("assistant");
      expect(result.messages[0].blocks[0].blockType).toBe("text");
      if (result.messages[0].blocks[0].blockType === "text") {
        expect(result.messages[0].blocks[0].props.children).toBe("Hello!");
      }
      // Check finish reason and usage
      expect(result.messages[0].finishReason).toBe("stop");
      expect(result.usage).toEqual({
        prompt_tokens: 10,
        completion_tokens: 5,
        total_tokens: 15,
      });
    });

    it("should map custom output format", () => {
      const data = {
        text: "This is the answer",
        usage: {
          prompt_tokens: 180,
          completion_tokens: 219,
          total_tokens: 399,
        },
        finish_reason: "stop",
      };
      const result = mapOpenAIMessages(data, { fieldType: "output" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].role).toBe("assistant");
      expect(result.messages[0].blocks).toHaveLength(1);
      expect(result.messages[0].blocks[0].blockType).toBe("text");
      if (result.messages[0].blocks[0].blockType === "text") {
        expect(result.messages[0].blocks[0].props.children).toBe(
          "This is the answer",
        );
      }
      // Check finish reason and usage
      expect(result.messages[0].finishReason).toBe("stop");
      expect(result.usage).toEqual({
        prompt_tokens: 180,
        completion_tokens: 219,
        total_tokens: 399,
      });
    });

    it("should map custom output format with minimal data", () => {
      const data = {
        text: "Simple response",
      };
      const result = mapOpenAIMessages(data, { fieldType: "output" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].role).toBe("assistant");
      if (result.messages[0].blocks[0].blockType === "text") {
        expect(result.messages[0].blocks[0].props.children).toBe(
          "Simple response",
        );
      }
    });

    it("should map only the reply of a conversation logged as output", () => {
      // The Open WebUI Opik filter logs the whole chat as output; the earlier
      // turns are already in the input, so only the reply is mapped
      const data = {
        model: "gpt-4o-mini",
        messages: [
          { id: "m-1", role: "user", content: "Capital of France?" },
          { id: "m-2", role: "assistant", content: "Paris." },
          { id: "m-3", role: "user", content: "And of Spain?" },
          {
            id: "m-4",
            role: "assistant",
            content: "Madrid.",
            info: null,
            output: [{ type: "message", role: "assistant", content: [] }],
          },
        ],
      };
      const result = mapOpenAIMessages(data, { fieldType: "output" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].role).toBe("assistant");
      expect(result.messages[0].id).toContain("output");
      if (result.messages[0].blocks[0].blockType === "text") {
        expect(result.messages[0].blocks[0].props.children).toBe("Madrid.");
      }
    });

    it("should keep every message of an output conversation without a user turn", () => {
      const data = {
        messages: [
          { role: "assistant", content: "Let me check." },
          { role: "assistant", content: "Done." },
        ],
      };
      const result = mapOpenAIMessages(data, { fieldType: "output" });

      expect(result.messages).toHaveLength(2);
    });

    it("should map a direct message array logged as output", () => {
      const data = [{ role: "assistant", content: "Hello!" }];
      const result = mapOpenAIMessages(data, { fieldType: "output" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].role).toBe("assistant");
    });
  });

  describe("GenAI semantic-convention parts", () => {
    it("should map text parts of input and output messages", () => {
      const input = {
        messages: [
          { role: "system", parts: [{ type: "text", content: "Be brief" }] },
          {
            role: "user",
            parts: [{ type: "text", content: "Capital of France?" }],
          },
        ],
      };
      const output = {
        messages: [
          {
            role: "assistant",
            parts: [{ type: "text", content: "Paris." }],
            finish_reason: "stop",
          },
        ],
      };

      const inputResult = mapOpenAIMessages(input, { fieldType: "input" });
      const outputResult = mapOpenAIMessages(output, { fieldType: "output" });

      expect(
        inputResult.messages.map((message) => [
          message.role,
          message.blocks.map((block) => block.props),
        ]),
      ).toEqual([
        [
          "system",
          [{ children: "Be brief", role: "system", showMoreButton: true }],
        ],
        [
          "user",
          [
            {
              children: "Capital of France?",
              role: "user",
              showMoreButton: true,
            },
          ],
        ],
      ]);
      expect(outputResult.messages).toHaveLength(1);
      expect(
        outputResult.messages[0].blocks.map((block) => block.props),
      ).toEqual([
        { children: "Paris.", role: "assistant", showMoreButton: true },
      ]);
    });

    it("should map tool calls, tool responses, reasoning and media in order", () => {
      const data = {
        messages: [
          {
            role: "assistant",
            parts: [
              { type: "reasoning", content: "Need the weather" },
              {
                type: "tool_call",
                id: "call_1",
                name: "get_weather",
                arguments: { city: "Paris" },
              },
            ],
          },
          {
            role: "tool",
            parts: [
              {
                type: "tool_call_response",
                id: "call_1",
                response: { temperature: 21 },
              },
            ],
          },
          {
            role: "user",
            parts: [
              {
                type: "uri",
                modality: "image",
                uri: "https://example.com/cat.png",
              },
              {
                type: "blob",
                modality: "audio",
                mime_type: "audio/wav",
                content: "UklGRg==",
              },
              { type: "file", modality: "video", file_id: "file_1" },
            ],
          },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(
        result.messages.map((message) =>
          message.blocks.map((block) => [block.blockType, block.props]),
        ),
      ).toEqual([
        [
          [
            "text",
            {
              children: "Need the weather",
              role: "assistant",
              showMoreButton: true,
            },
          ],
          [
            "code",
            {
              code: JSON.stringify({ city: "Paris" }, null, 2),
              label: "get_weather",
            },
          ],
        ],
        [
          [
            "code",
            {
              code: JSON.stringify({ temperature: 21 }, null, 2),
              label: "Tool result",
            },
          ],
        ],
        [
          [
            "image",
            {
              images: [{ url: "https://example.com/cat.png", name: "image 1" }],
            },
          ],
          [
            "audio",
            {
              audios: [
                { url: "data:audio/wav;base64,UklGRg==", name: "audio 2" },
              ],
            },
          ],
          [
            "code",
            {
              code: JSON.stringify(
                { type: "file", modality: "video", file_id: "file_1" },
                null,
                2,
              ),
              label: "file",
            },
          ],
        ],
      ]);
    });

    it("should keep the media placeholder of a blob replaced by preprocessing", () => {
      const png =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";
      const data = {
        messages: [
          {
            role: "user",
            parts: [
              {
                type: "blob",
                modality: "image",
                mime_type: "image/png",
                content: png,
              },
              {
                type: "blob",
                modality: "audio",
                mime_type: "audio/wav",
                content: "[input-attachment-1-1768916401606.wav]",
              },
            ],
          },
        ],
      };

      const { formattedData, media } = processInputDataInternal(data);
      const result = mapOpenAIMessages(formattedData, { fieldType: "input" });

      expect(media).toEqual([
        {
          url: `data:image/png;base64,${png}`,
          name: "Base64: [image_0]",
          hasPlaceholder: true,
          type: "image",
        },
      ]);
      expect(
        result.messages[0].blocks.map((block) => [
          block.blockType,
          block.props,
        ]),
      ).toEqual([
        ["image", { images: [{ url: "[image_0]", name: "image 1" }] }],
        [
          "audio",
          {
            audios: [
              {
                url: "[input-attachment-1-1768916401606.wav]",
                name: "audio 2",
              },
            ],
          },
        ],
      ]);
    });

    it("should detect the MIME type of a blob without mime_type from its content", () => {
      const wav = "UklGRiQAAABXQVZFZm10IBAAAAA=";
      const unknown = "AAAAAAAAAAAA";
      const data = {
        messages: [
          {
            role: "user",
            parts: [
              { type: "blob", modality: "audio", content: wav },
              { type: "blob", modality: "audio", content: unknown },
            ],
          },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(
        result.messages[0].blocks.map((block) => [
          block.blockType,
          block.props,
        ]),
      ).toEqual([
        [
          "audio",
          {
            audios: [{ url: `data:audio/wav;base64,${wav}`, name: "audio 1" }],
          },
        ],
        [
          "audio",
          {
            audios: [
              {
                url: `data:application/octet-stream;base64,${unknown}`,
                name: "audio 2",
              },
            ],
          },
        ],
      ]);
    });

    it("should map Gemini-style untyped text parts to text", () => {
      const data = {
        messages: [
          { role: "user", parts: [{ text: "Summarise this" }] },
          { role: "assistant", parts: [{ text: "Done." }] },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(
        result.messages.map((message) =>
          message.blocks.map((block) => [block.blockType, block.props]),
        ),
      ).toEqual([
        [
          [
            "text",
            { children: "Summarise this", role: "user", showMoreButton: true },
          ],
        ],
        [
          [
            "text",
            { children: "Done.", role: "assistant", showMoreButton: true },
          ],
        ],
      ]);
    });
  });

  describe("GenAI system instructions", () => {
    it("should read string system instructions as one text part", () => {
      const data = {
        messages: [{ role: "user", parts: [{ type: "text", content: "Hi" }] }],
        "gen_ai.system_instructions": "Be brief.",
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(result).toEqual({
        messages: [
          {
            id: "input-0",
            role: "system",
            label: undefined,
            blocks: [
              {
                blockType: "text",
                component: PrettyLLMMessage.TextBlock,
                props: {
                  children: "Be brief.",
                  role: "system",
                  showMoreButton: true,
                },
              },
            ],
          },
          {
            id: "input-1",
            role: "user",
            label: undefined,
            blocks: [
              {
                blockType: "text",
                component: PrettyLLMMessage.TextBlock,
                props: { children: "Hi", role: "user", showMoreButton: true },
              },
            ],
          },
        ],
      });
    });
    it("should keep a system message from messages after the system instructions", () => {
      const data = {
        messages: [
          { role: "system", content: "Sys A" },
          { role: "user", content: "hi" },
        ],
        "gen_ai.system_instructions": [{ type: "text", content: "Sys B" }],
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(result).toEqual({
        messages: [
          {
            id: "input-0",
            role: "system",
            label: undefined,
            blocks: [
              {
                blockType: "text",
                component: PrettyLLMMessage.TextBlock,
                props: {
                  children: "Sys B",
                  role: "system",
                  showMoreButton: true,
                },
              },
            ],
          },
          {
            id: "input-1",
            role: "system",
            label: undefined,
            blocks: [
              {
                blockType: "text",
                component: PrettyLLMMessage.TextBlock,
                props: {
                  children: "Sys A",
                  role: "system",
                  showMoreButton: true,
                },
              },
            ],
          },
          {
            id: "input-2",
            role: "user",
            label: undefined,
            blocks: [
              {
                blockType: "text",
                component: PrettyLLMMessage.TextBlock,
                props: { children: "hi", role: "user", showMoreButton: true },
              },
            ],
          },
        ],
      });
    });
  });

  describe("Edge cases", () => {
    it("should return empty result for null data", () => {
      expect(mapOpenAIMessages(null, { fieldType: "input" })).toEqual({
        messages: [],
      });
    });

    it("should return empty result for undefined data", () => {
      expect(mapOpenAIMessages(undefined, { fieldType: "input" })).toEqual({
        messages: [],
      });
    });

    it("should return empty result when fieldType is not specified", () => {
      const data = [{ role: "user", content: "Hello" }];
      expect(mapOpenAIMessages(data, {})).toEqual({ messages: [] });
    });

    it("should return empty result for invalid format", () => {
      const data = { invalid: "format" };
      expect(mapOpenAIMessages(data, { fieldType: "input" })).toEqual({
        messages: [],
      });
    });
  });

  describe("Legacy function role handling", () => {
    it("should normalize legacy function role to tool in standard format", () => {
      const data = {
        messages: [
          {
            role: "function",
            name: "get_weather",
            content: '{"temperature": 72, "condition": "sunny"}',
          },
        ],
      };
      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].role).toBe("tool");
      expect(result.messages[0].label).toBe("get_weather");
      expect(result.messages[0].blocks).toHaveLength(1);
      expect(result.messages[0].blocks[0].blockType).toBe("code");
    });

    it("should normalize legacy function role to tool in direct array format", () => {
      const data = [
        {
          role: "function",
          name: "calculate_sum",
          content: '{"result": 42}',
        },
      ];
      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].role).toBe("tool");
      expect(result.messages[0].label).toBe("calculate_sum");
      expect(result.messages[0].blocks).toHaveLength(1);
      expect(result.messages[0].blocks[0].blockType).toBe("code");
    });

    it("should normalize legacy function role in output format", () => {
      const data = {
        choices: [
          {
            message: {
              role: "function",
              name: "search_database",
              content: '{"records": [1, 2, 3]}',
            },
            index: 0,
          },
        ],
      };
      const result = mapOpenAIMessages(data, { fieldType: "output" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].role).toBe("tool");
      expect(result.messages[0].label).toBe("search_database");
      expect(result.messages[0].blocks).toHaveLength(1);
      expect(result.messages[0].blocks[0].blockType).toBe("code");
    });

    it("should preserve function name as label when normalizing", () => {
      const data = {
        messages: [
          {
            role: "function",
            name: "my_custom_function",
            content: "Function result",
          },
        ],
      };
      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(result.messages[0].role).toBe("tool");
      expect(result.messages[0].label).toBe("my_custom_function");
    });

    it("should handle function role without name field", () => {
      const data = {
        messages: [
          {
            role: "function",
            content: "Some result",
          },
        ],
      };
      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(result.messages[0].role).toBe("tool");
      expect(result.messages[0].label).toBe(undefined);
    });

    it("should format JSON content in function messages", () => {
      const data = {
        messages: [
          {
            role: "function",
            name: "api_call",
            content: '{"status":"success","data":{"id":123}}',
          },
        ],
      };
      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(result.messages[0].blocks[0].blockType).toBe("code");
      if (result.messages[0].blocks[0].blockType === "code") {
        const code = result.messages[0].blocks[0].props.code;
        // Should be pretty-printed JSON
        expect(code).toContain("\n");
        expect(code).toContain("status");
        expect(code).toContain("success");
      }
    });
  });

  describe("Audio messages", () => {
    it("should handle message with audio and transcript", () => {
      const data = {
        choices: [
          {
            message: {
              role: "assistant",
              content: null,
              audio: {
                id: "audio_696a22a63a3c8191881b0c0e87a8c59c",
                data: "[output-attachment-1-1768563367373.wav]",
                expires_at: 1768566966,
                transcript:
                  "I received the first audio sample. Please go ahead and send the second one as well so I can confirm.",
              },
            },
            finish_reason: "stop",
            index: 0,
          },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "output" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].role).toBe("assistant");
      expect(result.messages[0].blocks).toHaveLength(2);

      // First block should be audio
      expect(result.messages[0].blocks[0].blockType).toBe("audio");
      if (result.messages[0].blocks[0].blockType === "audio") {
        expect(result.messages[0].blocks[0].props.audios).toEqual([
          {
            url: "[output-attachment-1-1768563367373.wav]",
            name: "audio_696a22a63a3c8191881b0c0e87a8c59c",
          },
        ]);
      }

      // Second block should be text with transcript
      expect(result.messages[0].blocks[1].blockType).toBe("text");
      if (result.messages[0].blocks[1].blockType === "text") {
        expect(result.messages[0].blocks[1].props.children).toBe(
          "I received the first audio sample. Please go ahead and send the second one as well so I can confirm.",
        );
        expect(result.messages[0].blocks[1].props.showMoreButton).toBe(true);
      }
    });

    it("should handle audio without transcript", () => {
      const data = {
        choices: [
          {
            message: {
              role: "assistant",
              content: null,
              audio: {
                id: "audio_123",
                data: "[audio-file.wav]",
              },
            },
          },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "output" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].blocks).toHaveLength(1);
      expect(result.messages[0].blocks[0].blockType).toBe("audio");
      if (result.messages[0].blocks[0].blockType === "audio") {
        expect(result.messages[0].blocks[0].props.audios).toEqual([
          {
            url: "[audio-file.wav]",
            name: "audio_123",
          },
        ]);
      }
    });

    it("should handle transcript without audio data", () => {
      const data = {
        choices: [
          {
            message: {
              role: "assistant",
              content: null,
              audio: {
                id: "audio_456",
                data: "",
                transcript: "This is just a transcript without audio data.",
              },
            },
          },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "output" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].blocks).toHaveLength(1);
      expect(result.messages[0].blocks[0].blockType).toBe("text");
      if (result.messages[0].blocks[0].blockType === "text") {
        expect(result.messages[0].blocks[0].props.children).toBe(
          "This is just a transcript without audio data.",
        );
      }
    });

    it("should handle audio with actual URL", () => {
      const data = {
        choices: [
          {
            message: {
              role: "assistant",
              content: null,
              audio: {
                id: "audio_789",
                data: "https://example.com/audio.wav",
                expires_at: 1768566966,
                transcript: "Audio with real URL",
              },
            },
          },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "output" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].blocks).toHaveLength(2);
      expect(result.messages[0].blocks[0].blockType).toBe("audio");
      if (result.messages[0].blocks[0].blockType === "audio") {
        expect(result.messages[0].blocks[0].props.audios).toEqual([
          {
            url: "https://example.com/audio.wav",
            name: "audio_789",
          },
        ]);
      }
    });

    it("should handle message with both content and audio", () => {
      const data = {
        choices: [
          {
            message: {
              role: "assistant",
              content: "Here is the audio response:",
              audio: {
                id: "audio_999",
                data: "[audio.wav]",
                transcript: "Transcript of the audio",
              },
            },
          },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "output" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].blocks).toHaveLength(3);

      // First block should be text content
      expect(result.messages[0].blocks[0].blockType).toBe("text");
      if (result.messages[0].blocks[0].blockType === "text") {
        expect(result.messages[0].blocks[0].props.children).toBe(
          "Here is the audio response:",
        );
      }

      // Second block should be audio
      expect(result.messages[0].blocks[1].blockType).toBe("audio");

      // Third block should be transcript
      expect(result.messages[0].blocks[2].blockType).toBe("text");
      if (result.messages[0].blocks[2].blockType === "text") {
        expect(result.messages[0].blocks[2].props.children).toBe(
          "Transcript of the audio",
        );
      }
    });

    it("should not create blocks when audio object is empty", () => {
      const data = {
        choices: [
          {
            message: {
              role: "assistant",
              content: null,
              audio: {
                id: "audio_empty",
                data: "",
              },
            },
          },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "output" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].blocks).toHaveLength(0);
    });
  });

  describe("Input audio content", () => {
    it("should handle input_audio content type in messages array", () => {
      const data = {
        messages: [
          {
            role: "user",
            content: [
              {
                type: "text",
                text: "I'm sending you two identical audio samples. Please confirm you received them.",
              },
              {
                type: "input_audio",
                input_audio: {
                  data: "[image_0]",
                  format: "wav",
                },
              },
              {
                type: "input_audio",
                input_audio: {
                  data: "[image_1]",
                  format: "wav",
                },
              },
            ],
          },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].role).toBe("user");
      expect(result.messages[0].blocks).toHaveLength(2);

      // First block should be text
      expect(result.messages[0].blocks[0].blockType).toBe("text");
      if (result.messages[0].blocks[0].blockType === "text") {
        expect(result.messages[0].blocks[0].props.children).toBe(
          "I'm sending you two identical audio samples. Please confirm you received them.",
        );
      }

      // Second block should be audio with both files
      expect(result.messages[0].blocks[1].blockType).toBe("audio");
      if (result.messages[0].blocks[1].blockType === "audio") {
        expect(result.messages[0].blocks[1].props.audios).toHaveLength(2);
        expect(result.messages[0].blocks[1].props.audios?.[0].url).toBe(
          "[image_0]",
        );
        expect(result.messages[0].blocks[1].props.audios?.[1].url).toBe(
          "[image_1]",
        );
      }
    });

    it("should handle mixed content with text, audio, and images", () => {
      const data = {
        messages: [
          {
            role: "user",
            content: [
              {
                type: "text",
                text: "Here is some content:",
              },
              {
                type: "input_audio",
                input_audio: {
                  data: "[audio_file.wav]",
                  format: "wav",
                },
              },
              {
                type: "text",
                text: "And an image:",
              },
              {
                type: "image_url",
                image_url: {
                  url: "[image_0]",
                },
              },
            ],
          },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].blocks).toHaveLength(4);

      // Verify block order: text, audio, text, image
      expect(result.messages[0].blocks[0].blockType).toBe("text");
      expect(result.messages[0].blocks[1].blockType).toBe("audio");
      expect(result.messages[0].blocks[2].blockType).toBe("text");
      expect(result.messages[0].blocks[3].blockType).toBe("image");
    });

    it("should handle input_audio with empty data", () => {
      const data = {
        messages: [
          {
            role: "user",
            content: [
              {
                type: "input_audio",
                input_audio: {
                  data: "",
                  format: "wav",
                },
              },
            ],
          },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(result.messages).toHaveLength(1);
      expect(result.messages[0].blocks).toHaveLength(0);
    });
  });

  describe("GenAI semantic-convention v0.1.0 schemas", () => {
    const withoutComponents = (result: ReturnType<typeof mapOpenAIMessages>) =>
      result.messages.map((message) => ({
        ...message,
        blocks: message.blocks.map((block) => ({
          blockType: block.blockType,
          props: block.props,
        })),
      }));

    it("should show gen_ai.system_instructions as a leading system message", () => {
      const data = {
        messages: [{ role: "user", parts: [{ type: "text", content: "Hi" }] }],
        "gen_ai.system_instructions": [
          { type: "text", content: "Be brief" },
          { type: "text", content: "Answer in French" },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(withoutComponents(result)).toEqual([
        {
          id: "input-0",
          role: "system",
          label: undefined,
          blocks: [
            {
              blockType: "text",
              props: {
                children: "Be brief",
                role: "system",
                showMoreButton: true,
              },
            },
            {
              blockType: "text",
              props: {
                children: "Answer in French",
                role: "system",
                showMoreButton: true,
              },
            },
          ],
        },
        {
          id: "input-1",
          role: "user",
          label: undefined,
          blocks: [
            {
              blockType: "text",
              props: { children: "Hi", role: "user", showMoreButton: true },
            },
          ],
        },
      ]);
    });

    it("should not repeat gen_ai.system_instructions that duplicate the system message", () => {
      const data = {
        messages: [
          { role: "system", content: "Be brief.  Answer in French" },
          { role: "user", parts: [{ type: "text", content: "Hi" }] },
        ],
        "gen_ai.system_instructions": [
          { type: "text", content: "Be brief." },
          { type: "text", content: "Answer in French" },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(withoutComponents(result)).toEqual([
        {
          id: "input-0",
          role: "system",
          label: undefined,
          blocks: [
            {
              blockType: "text",
              props: {
                children: "Be brief.  Answer in French",
                role: "system",
                showMoreButton: true,
              },
            },
          ],
        },
        {
          id: "input-1",
          role: "user",
          label: undefined,
          blocks: [
            {
              blockType: "text",
              props: { children: "Hi", role: "user", showMoreButton: true },
            },
          ],
        },
      ]);
    });

    it("should keep the non-text gen_ai.system_instructions parts when their text duplicates the system message", () => {
      const data = {
        messages: [
          {
            role: "system",
            parts: [{ type: "text", content: "Inspect this" }],
          },
          { role: "user", parts: [{ type: "text", content: "Hi" }] },
        ],
        "gen_ai.system_instructions": [
          { type: "text", content: "Inspect this" },
          {
            type: "uri",
            modality: "image",
            uri: "https://example.com/cat.png",
          },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(
        result.messages.map((message) => [
          message.role,
          message.blocks.map((block) => [block.blockType, block.props]),
        ]),
      ).toEqual([
        [
          "system",
          [
            [
              "image",
              {
                images: [
                  { url: "https://example.com/cat.png", name: "image 1" },
                ],
              },
            ],
          ],
        ],
        [
          "system",
          [
            [
              "text",
              {
                children: "Inspect this",
                role: "system",
                showMoreButton: true,
              },
            ],
          ],
        ],
        [
          "user",
          [["text", { children: "Hi", role: "user", showMoreButton: true }]],
        ],
      ]);
    });

    it("should not add an empty system message for non-object gen_ai.system_instructions entries", () => {
      const data = {
        messages: [
          {
            role: "system",
            parts: [{ type: "text", content: "Inspect this" }],
          },
          { role: "user", parts: [{ type: "text", content: "Hi" }] },
        ],
        "gen_ai.system_instructions": [
          { type: "text", content: "Inspect this" },
          "stray entry",
          42,
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(
        result.messages.map((message) => [
          message.role,
          message.blocks.map((block) => [block.blockType, block.props]),
        ]),
      ).toEqual([
        [
          "system",
          [
            [
              "text",
              {
                children: "Inspect this",
                role: "system",
                showMoreButton: true,
              },
            ],
          ],
        ],
        [
          "user",
          [["text", { children: "Hi", role: "user", showMoreButton: true }]],
        ],
      ]);
    });

    it("should not add a system message for gen_ai.system_instructions with only non-object entries", () => {
      const data = {
        messages: [{ role: "user", parts: [{ type: "text", content: "Hi" }] }],
        "gen_ai.system_instructions": ["stray entry", 42, null],
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(
        result.messages.map((message) => [
          message.role,
          message.blocks.map((block) => [block.blockType, block.props]),
        ]),
      ).toEqual([
        [
          "user",
          [["text", { children: "Hi", role: "user", showMoreButton: true }]],
        ],
      ]);
    });

    it.each([
      ["an empty string", ""],
      ["a blank string", "  "],
      ["an empty text part", [{ type: "text", content: "" }]],
    ])(
      "should not add a system message for gen_ai.system_instructions of %s",
      (_, instructions) => {
        const data = {
          messages: [
            { role: "user", parts: [{ type: "text", content: "Hi" }] },
          ],
          "gen_ai.system_instructions": instructions,
        };

        const result = mapOpenAIMessages(data, { fieldType: "input" });

        expect(
          result.messages.map((message) => [
            message.role,
            message.blocks.map((block) => [block.blockType, block.props]),
          ]),
        ).toEqual([
          [
            "user",
            [["text", { children: "Hi", role: "user", showMoreButton: true }]],
          ],
        ]);
      },
    );

    it("should show gen_ai.system_instructions that differ from the system message before it", () => {
      const data = {
        messages: [
          { role: "system", parts: [{ type: "text", content: "Be brief" }] },
          { role: "user", parts: [{ type: "text", content: "Hi" }] },
        ],
        "gen_ai.system_instructions": [
          { type: "text", content: "Answer in French" },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(withoutComponents(result)).toEqual([
        {
          id: "input-0",
          role: "system",
          label: undefined,
          blocks: [
            {
              blockType: "text",
              props: {
                children: "Answer in French",
                role: "system",
                showMoreButton: true,
              },
            },
          ],
        },
        {
          id: "input-1",
          role: "system",
          label: undefined,
          blocks: [
            {
              blockType: "text",
              props: {
                children: "Be brief",
                role: "system",
                showMoreButton: true,
              },
            },
          ],
        },
        {
          id: "input-2",
          role: "user",
          label: undefined,
          blocks: [
            {
              blockType: "text",
              props: { children: "Hi", role: "user", showMoreButton: true },
            },
          ],
        },
      ]);
    });

    it("should keep the finish reason of each GenAI output message", () => {
      const data = {
        messages: [
          {
            role: "assistant",
            parts: [{ type: "text", content: "Paris." }],
            finish_reason: "stop",
          },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "output" });

      expect(withoutComponents(result)).toEqual([
        {
          id: "output-0",
          role: "assistant",
          label: undefined,
          finishReason: "stop",
          blocks: [
            {
              blockType: "text",
              props: {
                children: "Paris.",
                role: "assistant",
                showMoreButton: true,
              },
            },
          ],
        },
      ]);
    });

    it("should map transcription, compaction, video, server tool and undocumented parts", () => {
      const data = {
        messages: [
          {
            role: "assistant",
            parts: [
              { type: "transcription", content: "It is sunny" },
              {
                type: "compaction",
                id: "cmp_1",
                content: "The user asked for the weather",
              },
              {
                type: "uri",
                modality: "video",
                uri: "https://example.com/clip.mp4",
              },
              {
                type: "blob",
                modality: "video",
                mime_type: "video/mp4",
                content: "AAAAGGZ0eXBtcDQy",
              },
              {
                type: "server_tool_call",
                id: "srv_1",
                name: "web_search",
                server_tool_call: { type: "web_search", query: "weather" },
              },
              {
                type: "server_tool_call_response",
                id: "srv_1",
                server_tool_call_response: {
                  type: "web_search",
                  results: ["sunny"],
                },
              },
              {
                type: "_OTHER",
                type_original: "search_result",
                source: "https://example.com",
              },
            ],
          },
        ],
      };

      const result = mapOpenAIMessages(data, { fieldType: "input" });

      expect(withoutComponents(result)).toEqual([
        {
          id: "input-0",
          role: "assistant",
          label: undefined,
          blocks: [
            {
              blockType: "text",
              props: {
                children: "It is sunny",
                role: "assistant",
                showMoreButton: true,
              },
            },
            {
              blockType: "text",
              props: {
                children: "The user asked for the weather",
                role: "assistant",
                showMoreButton: true,
              },
            },
            {
              blockType: "video",
              props: {
                videos: [
                  { url: "https://example.com/clip.mp4", name: "video 3" },
                ],
              },
            },
            {
              blockType: "video",
              props: {
                videos: [
                  {
                    url: "data:video/mp4;base64,AAAAGGZ0eXBtcDQy",
                    name: "video 4",
                  },
                ],
              },
            },
            {
              blockType: "code",
              props: {
                code: JSON.stringify(
                  { type: "web_search", query: "weather" },
                  null,
                  2,
                ),
                label: "web_search",
              },
            },
            {
              blockType: "code",
              props: {
                code: JSON.stringify(
                  { type: "web_search", results: ["sunny"] },
                  null,
                  2,
                ),
                label: "Server tool result",
              },
            },
            {
              blockType: "code",
              props: {
                code: JSON.stringify(
                  {
                    type: "_OTHER",
                    type_original: "search_result",
                    source: "https://example.com",
                  },
                  null,
                  2,
                ),
                label: "search_result",
              },
            },
          ],
        },
      ]);
    });
  });
});

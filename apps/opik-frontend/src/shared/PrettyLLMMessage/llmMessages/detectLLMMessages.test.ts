import { describe, it, expect } from "vitest";
import { detectLLMMessages } from "./detectLLMMessages";

// The Anthropic and Bedrock detectors run before OpenAI's; these pin that each payload still lands on its own format.
describe("detectLLMMessages", () => {
  it.each([
    [
      "an OpenAI chat request",
      "input",
      { messages: [{ role: "user", content: "Hello" }] },
      "openai",
    ],
    [
      "an OpenAI multimodal request",
      "input",
      {
        messages: [
          {
            role: "user",
            content: [
              { type: "text", text: "What is this?" },
              {
                type: "image_url",
                image_url: { url: "https://example.com/a.png" },
              },
            ],
          },
        ],
      },
      "openai",
    ],
    [
      "an OpenAI tool round trip",
      "input",
      {
        messages: [
          {
            role: "assistant",
            content: null,
            tool_calls: [
              {
                id: "call_1",
                type: "function",
                function: { name: "f", arguments: "{}" },
              },
            ],
          },
          { role: "tool", tool_call_id: "call_1", content: "rain" },
        ],
      },
      "openai",
    ],
    [
      "GenAI semantic-convention messages",
      "input",
      {
        messages: [
          { role: "user", parts: [{ type: "text", content: "Hello" }] },
        ],
      },
      "openai",
    ],
    [
      "an OpenAI chat completion",
      "output",
      { choices: [{ message: { role: "assistant", content: "Hi" } }] },
      "openai",
    ],
    [
      "LangChain messages",
      "input",
      { messages: [{ type: "human", content: "Hello" }] },
      "langchain",
    ],
    ["a playground output", "output", { output: "Hi" }, "playground"],
    [
      "an Anthropic request",
      "input",
      {
        system: "Be brief.",
        messages: [{ role: "user", content: "Hello" }],
      },
      "anthropic",
    ],
    [
      "an Anthropic response",
      "output",
      { content: [{ type: "text", text: "Hi" }] },
      "anthropic",
    ],
    [
      "a Bedrock Converse request",
      "input",
      { messages: [{ role: "user", content: [{ text: "Hello" }] }] },
      "bedrock",
    ],
    [
      "a Bedrock Converse response",
      "output",
      {
        output: {
          message: { role: "assistant", content: [{ text: "Hi" }] },
        },
      },
      "bedrock",
    ],
    [
      "an OpenAI request with a top-level system and an image part",
      "input",
      {
        system: "Be brief.",
        messages: [
          {
            role: "user",
            content: [
              { type: "text", text: "What is this?" },
              {
                type: "image_url",
                image_url: { url: "https://example.com/a.png" },
              },
            ],
          },
        ],
      },
      "openai",
    ],
    [
      "an OpenAI request with a top-level system and a tool call",
      "input",
      {
        system: "Be brief.",
        messages: [
          { role: "user", content: "Weather in Paris?" },
          {
            role: "assistant",
            content: "",
            tool_calls: [
              {
                id: "call_1",
                type: "function",
                function: { name: "get_weather", arguments: "{}" },
              },
            ],
          },
        ],
      },
      "openai",
    ],
    [
      "a Gemini request",
      "input",
      { model: "gemini-2.5-flash", contents: "Hello" },
      "google",
    ],
    [
      "a Gemini response",
      "output",
      {
        candidates: [{ content: { role: "model", parts: [{ text: "Hi" }] } }],
      },
      "google",
    ],
  ] as const)("detects %s", (_, fieldType, data, format) => {
    expect(detectLLMMessages(data, { fieldType })).toEqual({
      supported: true,
      format,
      confidence: "medium",
    });
  });
});

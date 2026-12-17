import { describe, expect, it } from "vitest";
import { prettifyMessage } from "./traces";

/**
 * `prettifyMessage` takes a message object, string, or undefined, and transforms it
 * into a structured format with a "prettified" flag indicating whether it has been transformed.
 */
describe("prettifyMessage", () => {
  it("returns the content of the last message if config type is 'input'", () => {
    const message = { messages: [{ role: "user", content: "Hello" }] };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({ message: "Hello", prettified: true });
  });

  it("extracts the last text content when the last message contains an array", () => {
    const message = {
      messages: [
        {
          role: "user",
          content: [
            { type: "image", url: "image.png" },
            { type: "text", text: "Hello there" },
          ],
        },
      ],
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({ message: "Hello there", prettified: true });
  });

  it("returns the last text part of GenAI semantic-convention messages", () => {
    const input = {
      messages: [
        { role: "system", parts: [{ type: "text", content: "Be brief" }] },
        {
          role: "user",
          parts: [
            {
              type: "uri",
              modality: "image",
              uri: "https://example.com/cat.png",
            },
            { type: "text", content: "What is this?" },
          ],
        },
      ],
    };
    const output = {
      messages: [
        {
          role: "assistant",
          parts: [
            { type: "reasoning", content: "Looks like a cat" },
            { type: "text", content: "A cat." },
          ],
          finish_reason: "stop",
        },
      ],
    };

    expect(prettifyMessage(input, { type: "input" })).toEqual({
      message: "What is this?",
      prettified: true,
    });
    expect(prettifyMessage(output, { type: "output" })).toEqual({
      message: "A cat.",
      prettified: true,
    });
  });

  it("returns the last complete text part of a truncated GenAI semantic-convention message", () => {
    const blob = "A".repeat(200);
    const input = `{"messages":[{"role":"system","parts":[{"type":"text","content":"Be brief"}]},{"role":"user","parts":[{"type":"text","content":"Say \\"hi\\""},{"type":"blob","modality":"image","mime_type":"image/png","content":"${blob}`;
    const output = `{"messages":[{"role":"user","parts":[{"type":"text","content":"Hello"}]},{"role":"assistant","parts":[{"content":"Hi!","type":"text"},{"type":"blob","modality":"audio","content":"${blob}`;

    expect(prettifyMessage(input, { type: "input" })).toEqual({
      message: 'Say "hi"',
      prettified: true,
    });
    expect(prettifyMessage(output, { type: "output" })).toEqual({
      message: "Hi!",
      prettified: true,
    });
  });

  it("returns the last complete text part of the last user or assistant message when parts precede the role", () => {
    const blob = "A".repeat(200);
    const input = `{"messages":[{"parts":[{"type":"text","content":"Be brief"}],"role":"system"},{"parts":[{"type":"text","content":"What is this?"},{"type":"blob","modality":"image","mime_type":"image/png","content":"AAAA"}],"role":"user"},{"parts":[{"type":"text","content":"A cat."}],"role":"assistant"},{"parts":[{"type":"text","content":"And this?"},{"type":"blob","modality":"image","mime_type":"image/png","content":"AAAA"}],"role":"user"},{"parts":[{"type":"blob","modality":"image","mime_type":"image/png","content":"${blob}`;
    const output = `{"messages":[{"parts":[{"type":"text","content":"Hello"}],"role":"user"},{"parts":[{"type":"text","content":"Hi!"},{"type":"blob","modality":"audio","content":"AAAA"}],"role":"assistant","finish_reason":"stop"},{"parts":[{"type":"text","content":"Bye"},{"type":"blob","modality":"audio","content":"${blob}`;

    expect(prettifyMessage(input, { type: "input" })).toEqual({
      message: "And this?",
      prettified: true,
    });
    expect(prettifyMessage(output, { type: "output" })).toEqual({
      message: "Hi!",
      prettified: true,
    });
  });

  it("labels the parts of a GenAI message that has no text part", () => {
    const input = {
      messages: [
        { role: "system", parts: [{ type: "text", content: "Be brief" }] },
        {
          role: "user",
          parts: [
            {
              type: "uri",
              modality: "image",
              uri: "https://example.com/a.png",
            },
          ],
        },
      ],
    };
    const reasoningOutput = {
      messages: [
        {
          role: "assistant",
          parts: [
            { type: "reasoning", content: "Need the weather" },
            { type: "tool_call", name: "get_weather", arguments: {} },
          ],
        },
      ],
    };
    const toolCallOutput = {
      messages: [
        {
          role: "assistant",
          parts: [{ type: "tool_call", name: "get_weather", arguments: {} }],
        },
      ],
    };
    const otherOutput = {
      messages: [
        { role: "assistant", parts: [{ type: "server_tool_call", id: "1" }] },
      ],
    };

    expect(prettifyMessage(input, { type: "input" })).toEqual({
      message: "[image]",
      prettified: true,
    });
    expect(prettifyMessage(reasoningOutput, { type: "output" })).toEqual({
      message: "Need the weather",
      prettified: true,
    });
    expect(prettifyMessage(toolCallOutput, { type: "output" })).toEqual({
      message: "Tool call: get_weather",
      prettified: true,
    });
    expect(prettifyMessage(otherOutput, { type: "output" })).toEqual({
      message: "[server_tool_call]",
      prettified: true,
    });
  });

  it("labels the parts of a truncated GenAI message that has no complete text part", () => {
    const blob = "A".repeat(200);
    const input = `{"messages":[{"role":"system","parts":[{"type":"text","content":"Be brief"}]},{"role":"user","parts":[{"type":"blob","modality":"image","mime_type":"image/png","content":"${blob}`;
    const reasoningOutput = `{"messages":[{"role":"assistant","parts":[{"type":"reasoning","content":"Need the weather"},{"type":"tool_call","name":"get_weather","arguments":{"city":"${blob}`;
    const toolCallOutput = `{"messages":[{"role":"assistant","parts":[{"type":"tool_call","name":"get_weather","arguments":{"city":"Paris"}},{"type":"blob","modality":"audio","content":"${blob}`;
    const cutTextOutput = `{"messages":[{"role":"assistant","parts":[{"type":"tool_call","name":"get_weather","arguments":{}},{"type":"text","content":"${blob}`;

    expect(prettifyMessage(input, { type: "input" })).toEqual({
      message: "[image]",
      prettified: true,
    });
    expect(prettifyMessage(reasoningOutput, { type: "output" })).toEqual({
      message: "Need the weather",
      prettified: true,
    });
    expect(prettifyMessage(toolCallOutput, { type: "output" })).toEqual({
      message: "[audio]",
      prettified: true,
    });
    expect(prettifyMessage(cutTextOutput, { type: "output" })).toEqual({
      message: `${blob}…`,
      prettified: true,
    });
  });

  it("previews the visible start of a truncated GenAI message whose only text part is cut", () => {
    const input = `{"messages":[{"role":"system","parts":[{"type":"text","content":"Be brief"}]},{"role":"user","parts":[{"type":"text","content":"Summarise \\"this\\" long`;
    const reasoningOutput = `{"messages":[{"role":"assistant","parts":[{"type":"reasoning","content":"Thinking`;

    expect(prettifyMessage(input, { type: "input" })).toEqual({
      message: 'Summarise "this" long…',
      prettified: true,
    });
    expect(prettifyMessage(reasoningOutput, { type: "output" })).toEqual({
      message: "Thinking…",
      prettified: true,
    });
  });

  it("previews the visible start of a cut transcription or compaction part like a cut text part", () => {
    const transcriptionOutput = `{"messages":[{"role":"assistant","parts":[{"type":"blob","modality":"audio","content":"[audio_0]"},{"type":"transcription","content":"It is sunny in`;
    const compactionOutput = `{"messages":[{"role":"assistant","parts":[{"type":"compaction","content":"The user asked about`;

    expect(prettifyMessage(transcriptionOutput, { type: "output" })).toEqual({
      message: "It is sunny in…",
      prettified: true,
    });
    expect(prettifyMessage(compactionOutput, { type: "output" })).toEqual({
      message: "The user asked about…",
      prettified: true,
    });
  });

  it("prefers a complete text part over a cut one in a truncated GenAI message", () => {
    const input = `{"messages":[{"role":"user","parts":[{"type":"text","content":"First question"},{"type":"text","content":"Second, cut`;

    expect(prettifyMessage(input, { type: "input" })).toEqual({
      message: "First question",
      prettified: true,
    });
  });

  it("drops an escape sequence cut by truncation from a cut GenAI text part", () => {
    const cutEscape = `{"messages":[{"role":"user","parts":[{"type":"text","content":"Line one\\`;
    const cutUnicode = `{"messages":[{"role":"user","parts":[{"type":"text","content":"caf\\u00e9 and cr\\u00`;

    expect(prettifyMessage(cutEscape, { type: "input" })).toEqual({
      message: "Line one…",
      prettified: true,
    });
    expect(prettifyMessage(cutUnicode, { type: "input" })).toEqual({
      message: "café and cr…",
      prettified: true,
    });
  });

  it("shows the whole content of a GenAI text part cut right after its closing quote", () => {
    const input = `{"messages":[{"role":"user","parts":[{"type":"text","content":"Say \\"hi\\" back"`;

    expect(prettifyMessage(input, { type: "input" })).toEqual({
      message: 'Say "hi" back',
      prettified: true,
    });
  });

  describe("a ~10 KB GenAI payload cut at 10,000 chars", () => {
    const CUT_AT = 10000;
    const SYSTEM = `{"role":"system","parts":[{"type":"text","content":"You are a helpful assistant."}]}`;
    const sentences = Array.from(
      { length: 1000 },
      (_, i) => `Sentence ${i}.`,
    ).join(" ");
    // A payload whose text part holds every sentence, cut at CUT_AT, and its expected preview
    const cutPayload = (prefix: string, suffix: string) => ({
      payload: `${prefix}${sentences}${suffix}`.slice(0, CUT_AT),
      preview: `${sentences.slice(0, CUT_AT - prefix.length)}…`,
    });

    it.each([
      {
        name: "a user message whose role comes after its parts",
        type: "input" as const,
        prefix: `{"messages":[${SYSTEM},{"parts":[{"type":"text","content":"`,
        suffix: `"}],"role":"user"}]}`,
      },
      {
        name: "a parts-first user message without a system message",
        type: "input" as const,
        prefix: `{"messages":[{"parts":[{"type":"text","content":"`,
        suffix: `"}],"role":"user"}]}`,
      },
      {
        name: "a user message whose complete image part precedes the cut text part",
        type: "input" as const,
        prefix: `{"messages":[${SYSTEM},{"role":"user","parts":[{"type":"blob","modality":"image","mime_type":"image/png","content":"AAAA"},{"type":"text","content":"`,
        suffix: `"}]}]}`,
      },
      {
        name: "an assistant message whose role comes after its parts",
        type: "output" as const,
        prefix: `{"messages":[{"parts":[{"type":"text","content":"`,
        suffix: `"}],"role":"assistant","finish_reason":"stop"}]}`,
      },
      {
        name: "a part whose type comes after its content",
        type: "input" as const,
        prefix: `{"messages":[${SYSTEM},{"role":"user","parts":[{"content":"`,
        suffix: `","type":"text"}]}]}`,
      },
    ])("previews the cut text part of $name", ({ type, prefix, suffix }) => {
      const { payload, preview } = cutPayload(prefix, suffix);

      expect(prettifyMessage(payload, { type })).toEqual({
        message: preview,
        prettified: true,
      });
    });

    it("previews the last complete user message over a parts-first message whose role was cut off", () => {
      const prefix = `{"messages":[{"role":"user","parts":[{"type":"text","content":"Q1"}]},{"role":"assistant","parts":[{"type":"tool_call","name":"get_weather","arguments":{}}]},{"parts":[{"type":"tool_call_response","response":"`;
      const { payload } = cutPayload(prefix, `"}],"role":"tool"}]}`);

      expect(prettifyMessage(payload, { type: "input" })).toEqual({
        message: "Q1",
        prettified: true,
      });
    });

    it("shows the whole text of a parts-first user message cut right after its closing quote", () => {
      const prefix = `{"messages":[${SYSTEM},{"parts":[{"type":"text","content":"`;
      const content = sentences.slice(0, CUT_AT - prefix.length - 1);
      const input = `${prefix}${content}"}],"role":"user"}]}`;

      expect(input.slice(0, CUT_AT)).toBe(`${prefix}${content}"`);
      expect(
        prettifyMessage(input.slice(0, CUT_AT), { type: "input" }),
      ).toEqual({ message: content, prettified: true });
    });
  });

  it("doesn't preview a cut blob whose content comes before its type and modality as text", () => {
    const wav = `UklGRmQfAABXQVZF${"A".repeat(200)}`;
    const audioOnly = `{"messages":[{"role":"system","parts":[{"type":"text","content":"Be brief"}]},{"role":"user","parts":[{"content":"${wav}`;
    const imageThenAudio = `{"messages":[{"role":"user","parts":[{"content":"AAAA","modality":"image","type":"blob"},{"content":"${wav}`;

    // the generic scan, as for any truncated payload with nothing typed to preview
    expect(prettifyMessage(audioOnly, { type: "input" })).toEqual({
      message: "Be brief",
      prettified: true,
    });
    expect(prettifyMessage(imageThenAudio, { type: "input" })).toEqual({
      message: "[image]",
      prettified: true,
    });
  });

  it("previews a cut untyped text part that starts like an MPEG audio signature", () => {
    const input = `{"messages":[{"role":"user","parts":[{"type":"tool_call","name":"run"},{"content":"//usr/bin/env python3 and more`;

    expect(prettifyMessage(input, { type: "input" })).toEqual({
      message: "//usr/bin/env python3 and more…",
      prettified: true,
    });
  });

  it("keeps the generic text scan for a truncated Gemini-style message whose parts carry no type", () => {
    const input = `{"contents":[{"role":"user","parts":[{"text":"Summarise this"},{"inline_data":{"mime_type":"image/png","data":"${"A".repeat(200)}`;

    expect(prettifyMessage(input, { type: "input" })).toEqual({
      message: "Summarise this",
      prettified: true,
    });
  });

  it("returns the content of the last choice if config type is 'output'", () => {
    const message = {
      choices: [
        { message: { content: "How are you?" } },
        { message: { content: "I'm fine" } },
      ],
    };
    const result = prettifyMessage(message, { type: "output" });
    expect(result).toEqual({ message: "I'm fine", prettified: true });
  });

  it("returns the last assistant message of a conversation logged as output", () => {
    const message = {
      model: "llama3.1:8b",
      messages: [
        { id: "m-1", role: "user", content: "What is the capital of France?" },
        { id: "m-2", role: "assistant", content: "Paris." },
        { id: "m-3", role: "user", content: "And of Spain?" },
        { id: "m-4", role: "assistant", content: "Madrid." },
      ],
    };
    const result = prettifyMessage(message, { type: "output" });
    expect(result).toEqual({ message: "Madrid.", prettified: true });
  });

  it("unwraps a single key object to get its string value", () => {
    const message = { question: "What is your name?" };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({ message: "What is your name?", prettified: true });
  });

  it("extracts the correct string using a predefined key map when multiple keys exist", () => {
    const message = { query: "Explain recursion.", extra: "unused" };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({ message: "Explain recursion.", prettified: true });
  });

  it("returns the original message if it is already a string and marks it as prettified", () => {
    const message = "Simple string message";
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({
      message: "Simple string message",
      prettified: true,
    });
  });

  it("returns the original message content when it cannot be prettified", () => {
    const message = { otherKey: "Not relevant" };
    const result = prettifyMessage(message, { type: "output" });
    expect(result).toEqual({ message: "Not relevant", prettified: true });
  });

  it("gracefully handles an undefined message", () => {
    const result = prettifyMessage(undefined, { type: "input" });
    expect(result).toEqual({ message: undefined, prettified: false });
  });

  it("handles ADK input message format", () => {
    const message = { parts: [{ text: "Hello ADK" }] };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({ message: "Hello ADK", prettified: true });
  });

  it("handles ADK spans input message format", () => {
    const message = { contents: [{ parts: [{ text: "Hello ADK" }] }] };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({ message: "Hello ADK", prettified: true });
  });

  it("handles ADK output message format", () => {
    const message = {
      content: {
        parts: [{ text: "ADK Response" }],
      },
    };
    const result = prettifyMessage(message, { type: "output" });
    expect(result).toEqual({ message: "ADK Response", prettified: true });
  });

  it("handles LangGraph input message format", () => {
    const message = {
      messages: [{ type: "human", content: "User message" }],
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({ message: "User message", prettified: true });
  });

  it("handles LangGraph input with array content in human message", () => {
    const message = {
      messages: [
        {
          content: [{ type: "text", text: "[2026-01-12 19:22:36] Hi there" }],
          additional_kwargs: { timestamp: 1768245756358 },
          response_metadata: {},
          type: "human",
          name: null,
          id: null,
        },
      ],
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({
      message: "[2026-01-12 19:22:36] Hi there",
      prettified: true,
    });
  });

  it("handles LangGraph input with array content and system message last", () => {
    const message = {
      messages: [
        {
          content: [{ type: "text", text: "What is the weather?" }],
          type: "human",
        },
        {
          content: "You are a helpful assistant.",
          type: "system",
        },
      ],
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({
      message: "What is the weather?",
      prettified: true,
    });
  });

  it("handles LangGraph input with multiple human messages and returns the last one", () => {
    const message = {
      messages: [
        { type: "human", content: "First user message" },
        { type: "ai", content: "AI response" },
        { type: "human", content: "Second user message" },
        { type: "ai", content: "Another AI response" },
        { type: "human", content: "Last user message" },
      ],
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({ message: "Last user message", prettified: true });
  });

  it("handles LangGraph output message format with multiple AI messages", () => {
    const message = {
      messages: [
        { type: "human", content: "User question" },
        { type: "ai", content: "AI response 1" },
        { type: "human", content: "Follow-up question" },
        { type: "ai", content: "AI response 2" },
      ],
    };
    const result = prettifyMessage(message, { type: "output" });
    expect(result).toEqual({
      message: "AI response 2",
      prettified: true,
    });
  });

  it("handles LangChain input with multiple human messages and returns the last one", () => {
    const message = {
      messages: [
        [
          { type: "human", content: "First user message" },
          { type: "ai", content: "AI response" },
          { type: "human", content: "Last user message" },
        ],
      ],
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({ message: "Last user message", prettified: true });
  });

  it("handles LangChain input with array content in human message and system message last", () => {
    // This is the exact format from the customer's issue - LangChain batched format
    // with array content in human messages
    const message = {
      messages: [
        [
          {
            content: "You are a helpful assistant.",
            type: "system",
          },
          {
            content: [
              { type: "text", text: "To start off… what should I call you?" },
            ],
            type: "ai",
          },
          {
            content: [{ type: "text", text: "[2026-01-09 19:27:46] Theo" }],
            type: "human",
          },
          {
            content: "",
            type: "system",
          },
        ],
      ],
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({
      message: "[2026-01-09 19:27:46] Theo",
      prettified: true,
    });
  });

  it("handles LangChain output with multiple AI messages and returns the last one", () => {
    const message = {
      generations: [
        [
          {
            text: "First AI response",
            message: {
              kwargs: { type: "ai" },
            },
          },
          {
            text: "Second AI response",
            message: {
              kwargs: { type: "ai" },
            },
          },
          {
            text: "Last AI response",
            message: {
              kwargs: { type: "ai" },
            },
          },
        ],
      ],
    };
    const result = prettifyMessage(message, { type: "output" });
    expect(result).toEqual({ message: "Last AI response", prettified: true });
  });

  it("uses default input type when config is not provided", () => {
    const message = { question: "Default input type" };
    const result = prettifyMessage(message);
    expect(result).toEqual({ message: "Default input type", prettified: true });
  });

  it("handles empty array content in messages", () => {
    const message = { messages: [{ content: [] }] };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({ message, prettified: false });
  });

  it("handles malformed choice objects in output", () => {
    const message = {
      choices: [{ incomplete: "data" }],
    };
    const result = prettifyMessage(message, { type: "output" });
    expect(result).toEqual({ message, prettified: false });
  });

  it("processes nested objects with predefined keys", () => {
    const message = {
      data: {
        response: "Nested response",
      },
    };
    const result = prettifyMessage(message, { type: "output" });
    expect(result).toEqual({ message: "Nested response", prettified: true });
  });

  it("handles OpenAI Agents input message with multiple user messages", () => {
    const message = {
      input: [
        { role: "system", content: "System message" },
        { role: "user", content: "User message 1" },
        { role: "assistant", content: "Assistant message" },
        { role: "user", content: "User message 2" },
      ],
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({
      message: "User message 1\n\n  ----------------- \n\nUser message 2",
      prettified: true,
    });
  });

  it("handles OpenAI Agents output message with multiple assistant outputs", () => {
    const message = {
      output: [
        {
          role: "assistant",
          type: "message",
          content: [{ type: "output_text", text: "Assistant response 1" }],
        },
        { role: "user", content: "User message" },
        {
          role: "assistant",
          type: "message",
          content: [{ type: "output_text", text: "Assistant response 2" }],
        },
      ],
    };
    const result = prettifyMessage(message, { type: "output" });
    expect(result).toEqual({
      message:
        "Assistant response 1\n\n  ----------------- \n\nAssistant response 2",
      prettified: true,
    });
  });

  it("handles Demo project blocks structure with text content", () => {
    const message = {
      role: "assistant",
      blocks: [
        {
          block_type: "text",
          text: "Opik is a tool that has been specifically designed to support high volumes of traces, making it suitable for monitoring production applications, particularly LLM applications.",
        },
      ],
    };
    const result = prettifyMessage(message, { type: "output" });
    expect(result).toEqual({
      message:
        "Opik is a tool that has been specifically designed to support high volumes of traces, making it suitable for monitoring production applications, particularly LLM applications.",
      prettified: true,
    });
  });

  it("handles Demo project blocks structure with multiple text blocks", () => {
    const message = {
      role: "assistant",
      blocks: [
        {
          block_type: "text",
          text: "First paragraph content.",
        },
        {
          block_type: "text",
          text: "Second paragraph content.",
        },
      ],
    };
    const result = prettifyMessage(message, { type: "output" });
    expect(result).toEqual({
      message: "First paragraph content.\n\nSecond paragraph content.",
      prettified: true,
    });
  });

  it("handles Demo project blocks structure with mixed block types, extracting only text blocks", () => {
    const message = {
      role: "assistant",
      blocks: [
        {
          block_type: "image",
          url: "https://example.com/image.jpg",
        },
        {
          block_type: "text",
          text: "This is the text content.",
        },
        {
          block_type: "code",
          language: "python",
          code: "print('hello')",
        },
      ],
    };
    const result = prettifyMessage(message, { type: "output" });
    expect(result).toEqual({
      message: "This is the text content.",
      prettified: true,
    });
  });

  it("handles Demo project nested blocks structure under output property", () => {
    const message = {
      output: {
        role: "assistant",
        blocks: [
          {
            block_type: "text",
            text: "Opik's morning routine before diving into LLM evaluations involves logging, viewing, and evaluating LLM traces using the Opik platform and LLM as a Judge evaluators. This allows for the identification and fixing of issues in the LLM application.",
          },
        ],
      },
    };
    const result = prettifyMessage(message, { type: "output" });
    expect(result).toEqual({
      message:
        "Opik's morning routine before diving into LLM evaluations involves logging, viewing, and evaluating LLM traces using the Opik platform and LLM as a Judge evaluators. This allows for the identification and fixing of issues in the LLM application.",
      prettified: true,
    });
  });

  it("handles OpenAI input with system message last by filtering to user messages", () => {
    const message = {
      messages: [
        { role: "user", content: "User message 1" },
        { role: "assistant", content: "Assistant response" },
        { role: "user", content: "User message 2" },
        { role: "system", content: "System instruction" },
      ],
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({
      message: "User message 2",
      prettified: true,
    });
  });

  it("returns the last user message of an OpenTelemetry gen_ai.prompt input", () => {
    const message = {
      "gen_ai.prompt": [
        { role: "system", content: "You are a bank assistant" },
        { role: "user", content: "What is my balance?" },
        { role: "assistant", content: "It is 100 EUR" },
        { role: "user", content: "And my last payment?" },
      ],
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({
      message: "And my last payment?",
      prettified: true,
    });
  });

  it("returns the last assistant message of an OpenTelemetry gen_ai.completion output", () => {
    const message = {
      "gen_ai.completion": [
        { role: "assistant", content: "Your balance is 1,250.00 EUR." },
      ],
    };
    const result = prettifyMessage(message, { type: "output" });
    expect(result).toEqual({
      message: "Your balance is 1,250.00 EUR.",
      prettified: true,
    });
  });

  it("returns the gen_ai.prompt user message when the prompt key holds no user message", () => {
    const message = {
      prompt: "Summarize the conversation",
      "gen_ai.prompt": [
        { role: "system", content: "You are a bank assistant" },
        { role: "user", content: "And my last payment?" },
      ],
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({
      message: "And my last payment?",
      prettified: true,
    });
  });

  it("handles OpenAI input with only system messages by falling back to generic logic", () => {
    const message = {
      messages: [
        { role: "system", content: "System instruction 1" },
        { role: "system", content: "System instruction 2" },
      ],
    };
    const result = prettifyMessage(message, { type: "input" });
    // Since there are no user messages, prettifyOpenAIMessageLogic returns undefined
    // and the generic logic will handle it (extracting the "messages" key)
    expect(result.message).toBeDefined();
  });

  it("parses JSON string and extracts text field", () => {
    const message = JSON.stringify({
      prompt: "Hello\nWorld",
      systemPrompt: "You are a helpful assistant.",
    });
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({ message: "Hello\nWorld", prettified: true });
  });

  it("extracts text field from backend-truncated JSON string", () => {
    const fullJson = JSON.stringify({
      prompt: "Hello\nWorld",
      systemPrompt: "A".repeat(11000),
    });
    const truncated = fullJson.slice(0, 10000);
    const result = prettifyMessage(truncated, { type: "input" });
    expect(result).toEqual({ message: "Hello\nWorld", prettified: true });
  });

  it("handles OpenAI input with mixed roles and returns last user message", () => {
    const message = {
      messages: [
        { role: "system", content: "System message" },
        { role: "user", content: "First user message" },
        { role: "assistant", content: "Assistant response" },
        { role: "system", content: "Another system message" },
        { role: "user", content: "Last user message" },
        { role: "system", content: "Final system message" },
      ],
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({
      message: "Last user message",
      prettified: true,
    });
  });

  it("handles OpenClaw input by stripping untrusted metadata blocks", () => {
    const message = {
      prompt:
        'Conversation info (untrusted metadata):\n```json\n{\n  "message_id": "54",\n  "sender": "JF"\n}\n```\n\nSender (untrusted metadata):\n```json\n{\n  "label": "JF",\n  "id": "123"\n}\n```\n\nWhat is the weather?',
      systemPrompt: "You are a personal assistant.",
      imagesCount: 0,
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({
      message: "What is the weather?",
      prettified: true,
    });
  });

  it("handles OpenClaw output by extracting the output string", () => {
    const message = {
      output: "The weather is sunny today.",
      lastAssistant: {
        role: "assistant",
        content: [{ type: "text", text: "The weather is sunny today." }],
        model: "gpt-5.1-codex",
      },
    };
    const result = prettifyMessage(message, { type: "output" });
    expect(result).toEqual({
      message: "The weather is sunny today.",
      prettified: true,
    });
  });

  it("handles OpenClaw input with no metadata blocks", () => {
    const message = {
      prompt: "Just a plain question",
      systemPrompt: "You are a personal assistant.",
      imagesCount: 0,
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({
      message: "Just a plain question",
      prettified: true,
    });
  });

  it("handles OpenClaw input by stripping leading timestamp", () => {
    const message = {
      prompt: "[Fri 2026-03-06 11:35 GMT+1] Hi",
      systemPrompt: "You are a personal assistant.",
      imagesCount: 0,
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({
      message: "Hi",
      prettified: true,
    });
  });

  it("handles OpenClaw input with metadata blocks and timestamp", () => {
    const message = {
      prompt:
        'Conversation info (untrusted metadata):\n```json\n{\n  "id": "1"\n}\n```\n\n[Fri 2026-03-06 12:08 GMT+1] Hi OpenClaw!!! How are you doing today?',
      systemPrompt: "You are a personal assistant.",
      imagesCount: 0,
    };
    const result = prettifyMessage(message, { type: "input" });
    expect(result).toEqual({
      message: "Hi OpenClaw!!! How are you doing today?",
      prettified: true,
    });
  });
});

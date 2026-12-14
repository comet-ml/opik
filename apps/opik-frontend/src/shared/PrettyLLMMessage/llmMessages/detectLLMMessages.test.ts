import { describe, it, expect } from "vitest";
import { detectLLMMessages } from "./detectLLMMessages";
import { getFormatHintForProvider } from "./providerFormatHint";

// Valid for the OpenAI detector, and for the Anthropic one when hinted
const PLAIN_MESSAGES = { messages: [{ role: "user", content: "Hi" }] };

// Valid for the OpenAI and LangChain detectors
const OPENAI_AND_LANGCHAIN = {
  messages: [{ role: "user", type: "human", content: "Hi" }],
};

describe("detectLLMMessages", () => {
  it("uses the registry order without a hint", () => {
    expect(detectLLMMessages(PLAIN_MESSAGES, { fieldType: "input" })).toEqual({
      supported: true,
      format: "openai",
      confidence: "medium",
    });
  });

  it("tries the hinted format first", () => {
    expect(
      detectLLMMessages(PLAIN_MESSAGES, { fieldType: "input" }, "anthropic"),
    ).toEqual({ supported: true, format: "anthropic", confidence: "high" });

    expect(
      detectLLMMessages(
        OPENAI_AND_LANGCHAIN,
        { fieldType: "input" },
        "langchain",
      ),
    ).toEqual({ supported: true, format: "langchain", confidence: "high" });
  });

  it("falls back to the other formats when the hinted one does not match", () => {
    // LangChain's ChatAnthropic records provider "anthropic" but logs LangChain messages
    const langchain = { messages: [{ type: "human", content: "Hi" }] };
    expect(
      detectLLMMessages(langchain, { fieldType: "input" }, "anthropic"),
    ).toEqual({ supported: true, format: "langchain", confidence: "low" });

    // LiteLLM logs OpenAI messages for Anthropic models
    const openai = {
      messages: [
        { role: "system", content: "Be brief." },
        { role: "user", content: "Hi" },
      ],
    };
    expect(
      detectLLMMessages(openai, { fieldType: "input" }, "anthropic"),
    ).toEqual({ supported: true, format: "openai", confidence: "low" });
  });

  it("falls back when the hinted format has no implementation", () => {
    expect(
      detectLLMMessages(PLAIN_MESSAGES, { fieldType: "input" }, "google"),
    ).toEqual({ supported: true, format: "openai", confidence: "low" });
  });

  it("ignores a hint that names an inherited property", () => {
    expect(
      detectLLMMessages(PLAIN_MESSAGES, { fieldType: "input" }, "__proto__"),
    ).toEqual({ supported: true, format: "openai", confidence: "low" });
  });

  it("detects the Anthropic output the Python SDK logs only for anthropic spans", () => {
    const pythonSdkOutput = { content: [{ type: "text", text: "Ahoy!" }] };

    expect(
      detectLLMMessages(pythonSdkOutput, { fieldType: "output" }).supported,
    ).toBe(false);
    expect(
      detectLLMMessages(
        pythonSdkOutput,
        { fieldType: "output" },
        getFormatHintForProvider("anthropic"),
      ),
    ).toEqual({ supported: true, format: "anthropic", confidence: "high" });
  });
});

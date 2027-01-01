import { describe, it, expect, vi, beforeEach } from "vitest";
import { VercelAIChatModel } from "@/evaluation/models/VercelAIChatModel";
import type { SupportedModelId } from "@/evaluation/models/providerDetection";
import { generateText, type LanguageModel } from "ai";

// Mock the AI SDK
vi.mock("ai", () => ({
  generateText: vi.fn().mockImplementation((params) => {
    // Return structured output when output is specified
    if (params.output) {
      return Promise.resolve({
        text: "",
        output: { score: true, reason: ["test reason"] },
        usage: { inputTokens: 10, outputTokens: 20 },
      });
    }
    // Return text response by default
    return Promise.resolve({
      text: "Generated text response",
      usage: { inputTokens: 10, outputTokens: 20 },
    });
  }),
  Output: {
    object: vi.fn().mockImplementation(({ schema }) => ({ schema })),
  },
}));

describe("VercelAIChatModel", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    process.env.OPENAI_API_KEY = "test-key";
  });

  describe("constructor", () => {
    it("should create instance with model ID string", () => {
      const model = new VercelAIChatModel("gpt-4o" as SupportedModelId);
      expect(model).toBeInstanceOf(VercelAIChatModel);
      expect(model.modelName).toBe("gpt-4o");
    });

    it("should create instance with LanguageModel", () => {
      const mockLanguageModel = {
        modelId: "custom-model",
      } as LanguageModel;
      const model = new VercelAIChatModel(mockLanguageModel);
      expect(model).toBeInstanceOf(VercelAIChatModel);
      expect(model.modelName).toBe("custom-model");
    });

    it("should accept provider options", () => {
      const model = new VercelAIChatModel("gpt-4o" as SupportedModelId, {
        apiKey: "custom-key",
        organization: "org-123",
      });
      expect(model).toBeInstanceOf(VercelAIChatModel);
    });
  });

  describe("generateString", () => {
    it("should generate text response", async () => {
      const model = new VercelAIChatModel("gpt-4o" as SupportedModelId);
      const response = await model.generateString("Test prompt");
      expect(response).toBe("Generated text response");
    });

    it("should generate structured output with schema", async () => {
      const { z } = await import("zod");
      const model = new VercelAIChatModel("gpt-4o" as SupportedModelId);
      const schema = z.object({
        score: z.boolean(),
        reason: z.array(z.string()),
      });
      const response = await model.generateString("Test prompt", schema);
      expect(response).toBe('{"score":true,"reason":["test reason"]}');
    });

    it("should merge generation options", async () => {
      const model = new VercelAIChatModel("gpt-4o" as SupportedModelId, {
        apiKey: "test-key",
        temperature: 0.7,
      });
      const response = await model.generateString("Test prompt", undefined, {
        maxTokens: 100,
      });
      expect(response).toBeDefined();
    });
  });

  describe("generateProviderResponse", () => {
    it("should generate provider response with messages", async () => {
      const model = new VercelAIChatModel("gpt-4o" as SupportedModelId);
      const response = await model.generateProviderResponse([
        { role: "user", content: "Hello!" },
      ]);
      expect(response).toBeDefined();
      expect(response).toHaveProperty("text");
    });

    it("should merge generation options", async () => {
      const model = new VercelAIChatModel("gpt-4o" as SupportedModelId, {
        apiKey: "test-key",
        temperature: 0.5,
      });
      const response = await model.generateProviderResponse(
        [{ role: "user", content: "Hello!" }],
        { maxTokens: 50 }
      );
      expect(response).toBeDefined();
    });
  });

  describe("maxTokens", () => {
    // The AI SDK only reads maxOutputTokens and silently ignores maxTokens.
    const sentParams = () => vi.mocked(generateText).mock.calls[0][0];

    it.each([
      ["maxTokens is renamed", { maxTokens: 100 }, 100],
      ["maxOutputTokens is kept", { maxOutputTokens: 200 }, 200],
      [
        "maxOutputTokens wins over maxTokens",
        { maxTokens: 100, maxOutputTokens: 200 },
        200,
      ],
      ["a maxTokens of 0 is not dropped", { maxTokens: 0 }, 0],
    ])("generateString: %s", async (_name, options, expected) => {
      const model = new VercelAIChatModel("gpt-4o" as SupportedModelId);
      await model.generateString("Test prompt", undefined, options);

      expect(sentParams()).toHaveProperty("maxOutputTokens", expected);
      expect(sentParams()).not.toHaveProperty("maxTokens");
    });

    it("generateString with a schema: maxTokens is renamed", async () => {
      const { z } = await import("zod");
      const model = new VercelAIChatModel("gpt-4o" as SupportedModelId);
      await model.generateString("Test prompt", z.object({}), {
        maxTokens: 100,
      });

      expect(sentParams()).toHaveProperty("maxOutputTokens", 100);
      expect(sentParams()).not.toHaveProperty("maxTokens");
    });

    it("generateProviderResponse: maxTokens is renamed", async () => {
      const model = new VercelAIChatModel("gpt-4o" as SupportedModelId);
      await model.generateProviderResponse(
        [{ role: "user", content: "Hello!" }],
        { maxTokens: 50 }
      );

      expect(sentParams()).toHaveProperty("maxOutputTokens", 50);
      expect(sentParams()).not.toHaveProperty("maxTokens");
    });

    it("sends no limit when none is set", async () => {
      const model = new VercelAIChatModel("gpt-4o" as SupportedModelId);
      await model.generateString("Test prompt", undefined, { temperature: 0 });

      expect(sentParams()).not.toHaveProperty("maxOutputTokens");
    });
  });
});

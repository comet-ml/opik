import {
  isNearPrice,
  looksPerToken,
  parseBuiltInPrices,
  parseLiteLlmUpload,
  perMillionToPerToken,
  perTokenToPerMillion,
} from "./litellm";
import { upsertMany } from "./single";

describe("price units", () => {
  it("turns dollars per token into dollars per 1M without float noise", () => {
    expect(perTokenToPerMillion(3e-6)).toBe("3");
    expect(perTokenToPerMillion(1.25e-6)).toBe("1.25");
    expect(perTokenToPerMillion(1.25e-7)).toBe("0.125");
    expect(perTokenToPerMillion(0)).toBe("0");
  });

  it("turns dollars per 1M back into dollars per token exactly", () => {
    expect(perMillionToPerToken("13.1")).toBe("0.0000131");
    expect(perMillionToPerToken("62.08")).toBe("0.00006208");
    expect(perMillionToPerToken("1500000")).toBe("1.5");
    expect(perMillionToPerToken("")).toBe("");
  });

  it("gives no per-token price for input that is not a positive number", () => {
    expect(perMillionToPerToken("1.2.3")).toBe("");
    expect(perMillionToPerToken("abc")).toBe("");
    expect(perMillionToPerToken("-5")).toBe("");
  });

  it.each([
    ["0.0000025", true],
    [" 0.000999 ", true],
    ["0.001", false],
    ["2.5", false],
    ["0", false],
    ["0.000", false],
    ["-0.0000025", false],
    ["", false],
    ["abc", false],
  ])("says whether %j looks like a per-token price", (value, expected) => {
    expect(looksPerToken(value)).toBe(expected);
  });

  it.each([
    ["2.5", "2.5", true],
    ["25", "2.5", true],
    ["0.25", "2.5", true],
    ["25.01", "2.5", false],
    ["0.249", "2.5", false],
    ["30000000", "2.5", false],
    ["0", "2.5", false],
    ["2.5", "0", false],
    ["2.5", undefined, false],
    ["-2.5", "-2.5", false],
    ["abc", "2.5", false],
  ])(
    "says whether %j is within ten times of the built-in %j, as the backend's range check",
    (price, reference, expected) => {
      expect(isNearPrice(price, reference)).toBe(expected);
    },
  );
});

describe("parseBuiltInPrices", () => {
  it("keeps token-priced models with their provider, mode and per-1M prices", () => {
    const prices = parseBuiltInPrices({
      sample_spec: { input_cost_per_token: 1 },
      "gpt-5": {
        litellm_provider: "openai",
        mode: "chat",
        input_cost_per_token: 1.25e-6,
        output_cost_per_token: 1e-5,
        cache_read_input_token_cost: 1.25e-7,
      },
      "dall-e-3": { litellm_provider: "openai", output_cost_per_image: 0.04 },
    });
    expect(prices).toEqual([
      {
        model: "gpt-5",
        provider: "openai",
        mode: "chat",
        input_price: "1.25",
        output_price: "10",
        cache_read_price: "0.125",
      },
    ]);
  });

  it("lets a later file replace a model of the same name, like the backend", () => {
    const prices = parseBuiltInPrices(
      {
        "openrouter/deepseek/deepseek-v4-pro": {
          litellm_provider: "openrouter",
          input_cost_per_token: 9e-7,
          output_cost_per_token: 1.5e-6,
        },
        "gpt-5": { litellm_provider: "openai", input_cost_per_token: 1.25e-6 },
      },
      {
        "openrouter/deepseek/deepseek-v4-pro": {
          litellm_provider: "openrouter",
          input_cost_per_token: 1.28e-6,
          output_cost_per_token: 2.56e-6,
        },
        "openrouter/aion-labs/aion-2.0": {
          litellm_provider: "openrouter",
          input_cost_per_token: 8e-7,
        },
      },
    );
    expect(prices).toEqual([
      {
        model: "openrouter/deepseek/deepseek-v4-pro",
        provider: "openrouter",
        input_price: "1.28",
        output_price: "2.56",
      },
      { model: "gpt-5", provider: "openai", input_price: "1.25" },
      {
        model: "openrouter/aion-labs/aion-2.0",
        provider: "openrouter",
        input_price: "0.8",
      },
    ]);
  });

  it("prices every name under one backend key with the row the backend keeps", () => {
    const prices = parseBuiltInPrices({
      "gemini-exp-1206": {
        litellm_provider: "gemini",
        input_cost_per_token: 3e-7,
        output_cost_per_token: 2.5e-6,
      },
      "gemini/gemini-exp-1206": {
        litellm_provider: "gemini",
        input_cost_per_token: 0,
        output_cost_per_token: 0,
      },
      "deepseek-chat": {
        litellm_provider: "deepseek",
        input_cost_per_token: 2.8e-7,
      },
      "deepseek/deepseek-chat": {
        litellm_provider: "deepseek",
        input_cost_per_token: 3e-7,
      },
    });
    expect(prices).toEqual([
      {
        model: "gemini-exp-1206",
        provider: "gemini",
        input_price: "0.3",
        output_price: "2.5",
      },
      {
        model: "gemini/gemini-exp-1206",
        provider: "gemini",
        input_price: "0.3",
        output_price: "2.5",
      },
      { model: "deepseek-chat", provider: "deepseek", input_price: "0.3" },
      {
        model: "deepseek/deepseek-chat",
        provider: "deepseek",
        input_price: "0.3",
      },
    ]);
  });

  it("leaves out a cache price of 0, which the backend bills at the input price", () => {
    const prices = parseBuiltInPrices({
      "glm-5": {
        litellm_provider: "acme",
        input_cost_per_token: 1e-6,
        output_cost_per_token: 3e-6,
        cache_read_input_token_cost: 0,
        cache_creation_input_token_cost: 0,
      },
      "free-model": {
        litellm_provider: "acme",
        input_cost_per_token: 0,
        output_cost_per_token: 0,
      },
    });

    expect(prices).toEqual([
      {
        model: "glm-5",
        provider: "acme",
        input_price: "1",
        output_price: "3",
      },
      {
        model: "free-model",
        provider: "acme",
        input_price: "0",
        output_price: "0",
      },
    ]);
  });

  it("leaves out the rows the backend never loads", () => {
    const prices = parseBuiltInPrices({
      "bedrock/us-east-1/anthropic.claude-v2:1": {
        litellm_provider: "bedrock",
        input_cost_per_token: 8e-6,
      },
      "no-provider-model": { input_cost_per_token: 1e-6 },
      "anthropic.claude-v2:1": {
        litellm_provider: "bedrock",
        input_cost_per_token: 8e-6,
      },
    });
    expect(prices.map((price) => price.model)).toEqual([
      "anthropic.claude-v2:1",
    ]);
  });
});

describe("parseLiteLlmUpload", () => {
  it("reads LiteLLM-format prices into organization rows", () => {
    const upload = parseLiteLlmUpload(
      JSON.stringify({
        "gpt-5": {
          litellm_provider: "openai",
          input_cost_per_token: 0.000001,
          output_cost_per_token: 0.00001,
          cache_read_input_token_cost: 0.000000125,
        },
        "acme-finetune-v3": {
          input_cost_per_token: 0.000002,
          note: "Contract 2026",
        },
      }),
    );
    expect(upload.errors).toEqual([]);
    expect(upload.rows).toEqual([
      {
        model: "gpt-5",
        provider: "openai",
        kind: "fixed",
        input_price: "1",
        output_price: "10",
        cache_read_price: "0.125",
      },
      {
        model: "acme-finetune-v3",
        provider: "",
        kind: "fixed",
        input_price: "2",
        note: "Contract 2026",
      },
    ]);
  });

  it("sends no cache price for a cache price of 0 and says so, instead of a row the backend refuses", () => {
    const upload = parseLiteLlmUpload(
      JSON.stringify({
        "gpt-5": {
          litellm_provider: "openai",
          input_cost_per_token: 0.000001,
          cache_read_input_token_cost: 0,
          cache_creation_input_token_cost: 0,
        },
        free: { input_cost_per_token: 0, cache_read_input_token_cost: 0 },
      }),
    );

    expect(upload.errors).toEqual([]);
    expect(upload.rows).toEqual([
      {
        model: "gpt-5",
        provider: "openai",
        kind: "fixed",
        input_price: "1",
        cache_read_price: null,
        cache_write_price: null,
      },
      {
        model: "free",
        provider: "",
        kind: "fixed",
        input_price: "0",
        cache_read_price: null,
      },
    ]);
    expect(upload.notes).toEqual([
      "Left out 3 cache prices of 0. Opik reads a cache price of 0 as no cache price, so those cached tokens use the built-in cache price, or the input price when there is none.",
    ]);
  });

  it("clears a saved cache price when the file sets it to 0", () => {
    const upload = parseLiteLlmUpload(
      JSON.stringify({
        "gpt-5": {
          litellm_provider: "openai",
          input_cost_per_token: 0.000001,
          cache_read_input_token_cost: 0,
        },
      }),
    );
    const { request } = upsertMany(
      {
        version: 3,
        rows: [
          {
            model: "gpt-5",
            provider: "openai",
            kind: "fixed",
            input_price: "1.25",
            cache_read_price: "0.5",
          },
        ],
      },
      upload.rows,
    );

    expect(request.rows).toEqual([
      { model: "gpt-5", provider: "openai", kind: "fixed", input_price: "1" },
    ]);
  });

  it("rounds a per-token price to the 10 decimals per 1M tokens a price can have", () => {
    const upload = parseLiteLlmUpload(
      JSON.stringify({
        thirds: {
          input_cost_per_token: 1.0416666666666667e-7,
          output_cost_per_token: 1 / 30_000_000,
        },
      }),
    );

    expect(upload.errors).toEqual([]);
    expect(upload.rows[0]).toMatchObject({
      input_price: "0.1041666667",
      output_price: "0.0333333333",
    });
    expect(upload.notes).toEqual([]);
  });

  it("keeps every entry of a model listed twice, which JSON.parse would drop", () => {
    const upload = parseLiteLlmUpload(`{
      "json-dup": {"litellm_provider": "acme", "input_cost_per_token": 0.000001, "note": "a \\"quoted\\" {note}"},
      "tags": {"litellm_provider": "x", "input_cost_per_token": 0.000002, "extra": [1, {"k": "v"}], "s": "x,y}"},
      "json-dup": {"litellm_provider": "acme", "input_cost_per_token": 0.000003}
    }`);
    expect(upload.errors).toEqual([]);
    expect(
      upload.rows.map((row) => [row.model, row.input_price, row.note]),
    ).toEqual([
      ["json-dup", "1", 'a "quoted" {note}'],
      ["tags", "2", undefined],
      ["json-dup", "3", undefined],
    ]);
  });

  it("explains broken JSON, wrong shapes and bad prices", () => {
    expect(parseLiteLlmUpload("{").errors[0]).toMatch(/valid JSON/);
    expect(parseLiteLlmUpload("[]").errors[0]).toMatch(/object of models/);
    const upload = parseLiteLlmUpload(
      JSON.stringify({
        a: { input_cost_per_token: -1 },
        b: { litellm_provider: "x" },
        c: 3,
      }),
    );
    expect(upload.rows).toEqual([]);
    expect(upload.errors).toEqual([
      "a: input_cost_per_token must be a number of dollars per token, 0 or more.",
      "a: no price fields found.",
      "b: no price fields found.",
      "c: expected an object of prices.",
    ]);
  });
});

import { parsePriceUpload } from "./csvUpload";
import { readUploadedRates } from "./uploadRates";
import type { ModelPriceFieldDef } from "./types";

const WEB_SEARCH: ModelPriceFieldDef = {
  field_key: "web_search_requests",
  label: "Web searches",
  category: "request",
  unit: "request",
  rate_per: 1000,
};

const AUDIO: ModelPriceFieldDef = {
  field_key: "audio_input_tokens",
  label: "Audio input tokens",
  category: "audio",
  unit: "token",
  rate_per: 1_000_000,
  built_in: true,
};

const FIELDS = [AUDIO, WEB_SEARCH];

const VIDEO_PER_MINUTE: ModelPriceFieldDef = {
  field_key: "video_duration_seconds",
  label: "Video seconds",
  category: "video",
  unit: "second",
  rate_per: 60,
};

const CSV_HEADER = "model,provider,type,input_price_per_1m,custom_rates";

describe("readUploadedRates", () => {
  it("reads the CSV cell, the JSON list and an object of rates", () => {
    expect(
      readUploadedRates("web_search_requests=10/1000; image_count=4E-2 ;"),
    ).toEqual({
      rates: [
        { field_key: "web_search_requests", rate: "10", per: 1000 },
        { field_key: "image_count", rate: "0.04" },
      ],
      errors: [],
    });
    expect(
      readUploadedRates([{ field_key: "web_search_requests", rate: "10.0" }]),
    ).toEqual({
      rates: [{ field_key: "web_search_requests", rate: "10" }],
      errors: [],
    });
    expect(readUploadedRates({ platform_fee: 1e-7 })).toEqual({
      rates: [{ field_key: "platform_fee", rate: "0.0000001" }],
      errors: [],
    });
    expect(readUploadedRates("")).toEqual({ rates: [], errors: [] });
  });

  it("refuses a rate that isn't a number above 0, or a bad quoted-per", () => {
    expect(readUploadedRates("a=x; b=0; c=1/0; d; =2").errors).toEqual([
      "a: Type a plain number, like 0.01",
      "b must be above 0. Leave it out if this model doesn't charge for it",
      "c: the number after the slash is what the rate is quoted per, a whole number from 1 to 1,000,000,000",
      '"d" isn\'t a custom rate, like web_search_requests=10/1000',
      "a custom rate has no usage key",
    ]);
    expect(readUploadedRates(5).errors).toEqual([
      'custom_rates must be an object of rates, like { "web_search_requests": 0.01 }',
    ]);
  });
});

describe("custom rates in an upload", () => {
  it("reads a CSV's rates on fields the organization has, and adds a field for a new key", () => {
    const upload = parsePriceUpload(
      [
        CSV_HEADER,
        'gpt-4o,openai,Override,2,"web_search_requests=10/1000; image_count=0.04"',
        "acme,Any provider,Custom,0.6,",
        "audio-only,Any provider,Custom,,AUDIO_INPUT_TOKENS=40/1000000",
      ].join("\n"),
      FIELDS,
    );

    expect(upload.errors).toEqual([]);
    expect(upload.notes).toEqual([]);
    expect(upload.rows.map((row) => row.custom_rates)).toEqual([
      [
        { field_key: "web_search_requests", rate: "10" },
        { field_key: "image_count", rate: "0.04" },
      ],
      [],
      [{ field_key: "audio_input_tokens", rate: "40" }],
    ]);
    expect(upload.newFields).toEqual([
      {
        field_key: "image_count",
        label: "Image count",
        category: "image",
        unit: "image",
        rate_per: 1,
      },
    ]);
  });

  it("quotes a new field per what the file says, and refuses a rate quoted per another amount than its field", () => {
    const upload = parsePriceUpload(
      [
        CSV_HEADER,
        "a,x,Custom,1,web_search_requests=0.01/1",
        "b,x,Custom,1,video_frames=2/1000",
      ].join("\n"),
      FIELDS,
    );

    expect(upload.errors).toEqual([
      "Line 2 (a): web_search_requests is quoted per request in the file, but its field is quoted per 1K requests. Change the rate to match.",
    ]);
    expect(upload.newFields).toEqual([
      expect.objectContaining({ field_key: "video_frames", rate_per: 1000 }),
    ]);
  });

  it("refuses a new key the backend would, and a key listed twice", () => {
    const upload = parsePriceUpload(
      [
        CSV_HEADER,
        "a,x,Custom,1,prompt_tokens=1",
        '"b",x,Custom,1,"web_search_requests=1/1000; Web_Search_Requests=2/1000"',
      ].join("\n"),
      FIELDS,
    );

    expect(upload.errors).toEqual([
      "Line 2 (a): prompt_tokens: Opik already bills this key as tokens, so a field on it would bill them twice",
      'Line 3 (b): "web_search_requests" is listed twice.',
    ]);
    expect(upload.newFields).toEqual([]);
  });

  it("reads the rates Export as JSON writes, and keeps a row's saved rates when it has none", () => {
    const upload = parsePriceUpload(
      JSON.stringify([
        {
          model: "gpt-4o",
          provider: "openai",
          type: "Override",
          input_price_per_1m: "2",
          custom_rates: [{ field_key: "web_search_requests", rate: "10" }],
        },
        { model: "acme", provider: "", type: "Custom", input_price_per_1m: 1 },
      ]),
      FIELDS,
    );

    expect(upload.errors).toEqual([]);
    expect(upload.rows[0].custom_rates).toEqual([
      { field_key: "web_search_requests", rate: "10" },
    ]);
    expect(upload.rows[1]).not.toHaveProperty("custom_rates");
  });

  it("adds a field from another organization's JSON export at the scale it was quoted in", () => {
    const upload = parsePriceUpload(
      JSON.stringify([
        {
          model: "acme",
          input_price_per_1m: "1",
          custom_rates: [
            { field_key: "web_fetch_requests", rate: "10", rate_per: 1000 },
          ],
        },
      ]),
      FIELDS,
    );

    expect(upload.errors).toEqual([]);
    expect(upload.newFields).toEqual([
      expect.objectContaining({
        field_key: "web_fetch_requests",
        rate_per: 1000,
      }),
    ]);
  });

  it("reads custom_rates under a key with spaces around it, like the other fields", () => {
    const upload = parsePriceUpload(
      JSON.stringify([
        {
          model: "gpt-4o",
          provider: "openai",
          input_price_per_1m: "2",
          " custom_rates ": [{ field_key: "web_search_requests", rate: "10" }],
        },
        { model: "acme", input_price_per_1m: 1, "custom_rates ": [] },
      ]),
      FIELDS,
    );

    expect(upload.errors).toEqual([]);
    expect(upload.rows.map((row) => row.custom_rates)).toEqual([
      [{ field_key: "web_search_requests", rate: "10" }],
      [],
    ]);
  });

  it("reads custom_rates in LiteLLM's format, keeping a model priced by rates alone", () => {
    const upload = parsePriceUpload(
      JSON.stringify({
        "gpt-5": {
          litellm_provider: "openai",
          input_cost_per_token: 0.000001,
          custom_rates: { web_search_requests: 0.01, platform_fee: 0.001 },
        },
        "search-only": { custom_rates: { web_search_requests: 0.025 } },
        broken: { input_cost_per_token: 0.000001, custom_rates: { x: 0 } },
      }),
      FIELDS,
    );

    expect(upload.errors).toEqual([
      "broken: x must be above 0. Leave it out if this model doesn't charge for it.",
    ]);
    expect(upload.rows.map((row) => [row.model, row.custom_rates])).toEqual([
      [
        "gpt-5",
        [
          { field_key: "web_search_requests", rate: "10" },
          { field_key: "platform_fee", rate: "0.001" },
        ],
      ],
      ["search-only", [{ field_key: "web_search_requests", rate: "25" }]],
    ]);
    expect(upload.newFields?.map((field) => field.field_key)).toEqual([
      "platform_fee",
    ]);
  });

  it("reads a LiteLLM file's rates per one unit, like its token prices, and quotes them per their field's unit", () => {
    const upload = parsePriceUpload(
      JSON.stringify({
        "gpt-5": {
          input_cost_per_token: 0.000001,
          custom_rates: {
            web_search_requests: 0.01,
            audio_input_tokens: 1.25e-11,
            video_duration_seconds: 0.07,
            web_fetch_requests: 0.002,
          },
        },
        "search-bot": { custom_rates: "web_search_requests=8/1000" },
      }),
      [...FIELDS, VIDEO_PER_MINUTE],
    );

    expect(upload.errors).toEqual([]);
    expect(upload.rows.map((row) => row.custom_rates)).toEqual([
      [
        { field_key: "web_search_requests", rate: "10" },
        { field_key: "audio_input_tokens", rate: "0.0000125" },
        { field_key: "video_duration_seconds", rate: "4.2" },
        { field_key: "web_fetch_requests", rate: "0.002" },
      ],
      [{ field_key: "web_search_requests", rate: "8" }],
    ]);
    expect(
      upload.newFields?.map((field) => [field.field_key, field.rate_per]),
    ).toEqual([["web_fetch_requests", 1]]);

    expect(
      parsePriceUpload(
        JSON.stringify({
          "gpt-5": {
            custom_rates: { audio_input_tokens: 2, web_fetch_requests: 1e-12 },
          },
        }),
        FIELDS,
      ).errors,
    ).toEqual([
      "gpt-5: audio_input_tokens is $2,000,000 per 1M tok, as a LiteLLM file's rates are per one unit. At most 1,000,000.",
      "gpt-5: web_fetch_requests is $0.000000000001 per request, as a LiteLLM file's rates are per one unit. At most 10 decimals.",
    ]);
  });

  it("refuses a LiteLLM rate that can't fit once quoted before converting it", () => {
    expect(
      parsePriceUpload(
        JSON.stringify({
          "gpt-5": {
            input_cost_per_token: 0.000001,
            custom_rates: {
              audio_input_tokens: "0.00000000000000000001",
              web_search_requests: 2000000,
            },
          },
        }),
        FIELDS,
      ).errors,
    ).toEqual([
      "gpt-5: audio_input_tokens: At most 10 decimals.",
      "gpt-5: web_search_requests: At most 1,000,000.",
    ]);
  });

  it("leaves rates out, as before, while custom rates are off", () => {
    const json = parsePriceUpload(
      JSON.stringify({
        "gpt-5": {
          input_cost_per_token: 0.000001,
          custom_rates: { web_search_requests: 10 },
        },
      }),
    );
    expect(json.rows[0]).not.toHaveProperty("custom_rates");
    expect(json.newFields).toEqual([]);
    expect(json.notes).toEqual([
      "Custom rates in the file aren't imported. Models keep the rates they have; change them in each model's drawer.",
    ]);
    expect(
      parsePriceUpload(
        JSON.stringify({
          "gpt-5": { input_cost_per_token: 0.000001, custom_rates: {} },
        }),
      ).notes,
    ).toEqual([]);

    const csv = parsePriceUpload(
      [CSV_HEADER, "a,x,Custom,1,web_search_requests=1/1000"].join("\n"),
    );
    expect(csv.rows[0]).not.toHaveProperty("custom_rates");
    expect(csv.notes).toEqual([
      "Custom rates in the file aren't imported. Models keep the rates they have; change them in each model's drawer.",
    ]);
  });
});

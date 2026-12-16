import { parsePriceUpload } from "./csvUpload";
import { readUploadedRates, readUploadedUnits } from "./uploadRates";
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
      units: [],
      errors: [],
    });
    expect(
      readUploadedRates([
        { field_key: "web_search_requests", rate: "10.0", unit: "Requests" },
      ]),
    ).toEqual({
      rates: [{ field_key: "web_search_requests", rate: "10" }],
      units: [{ field_key: "web_search_requests", unit: "request" }],
      errors: [],
    });
    expect(readUploadedRates({ platform_fee: 1e-7 })).toEqual({
      rates: [{ field_key: "platform_fee", rate: "0.0000001" }],
      units: [],
      errors: [],
    });
    expect(readUploadedRates("")).toEqual({ rates: [], units: [], errors: [] });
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

describe("readUploadedUnits", () => {
  it("reads a cell or an object of units, in any case and in the plural", () => {
    expect(
      readUploadedUnits("clip_seconds=Seconds; tts_chars = CHARACTER ;"),
    ).toEqual({
      units: [
        { field_key: "clip_seconds", unit: "second" },
        { field_key: "tts_chars", unit: "character" },
      ],
      errors: [],
    });
    expect(readUploadedUnits({ frames_out: "frames" }).units).toEqual([
      { field_key: "frames_out", unit: "frame" },
    ]);
    expect(readUploadedUnits(undefined)).toEqual({ units: [], errors: [] });
  });

  it("refuses a unit Opik doesn't know, a part without a unit, and a key given two units", () => {
    expect(
      readUploadedUnits("a=secs; b; =second; c=second; c=minute").errors,
    ).toEqual([
      "a: 'secs' isn't a unit Opik knows. Use second, millisecond, minute, character, image, frame, request, token or unit",
      '"b" isn\'t a unit, like clip_seconds=second',
      "a unit has no usage key",
      '"c" has more than one unit',
    ]);
    expect(readUploadedUnits({ a: 3 }).errors).toEqual([
      "a: '3' isn't a unit Opik knows. Use second, millisecond, minute, character, image, frame, request, token or unit",
    ]);
    expect(readUploadedUnits(["second"]).errors).toEqual([
      'custom_rate_units must be an object of units, like { "clip_seconds": "second" }',
    ]);
  });
});

describe("units in an upload", () => {
  const UNITS_HEADER =
    "model,provider,type,input_price_per_1m,custom_rates,custom_rate_units";
  const VIDEO: ModelPriceFieldDef = {
    field_key: "video_duration_seconds",
    label: "Video seconds",
    category: "video",
    unit: "second",
    rate_per: 1,
    built_in: true,
  };

  it("counts a new field in the unit the file gives it, with the category that unit has", () => {
    const upload = parsePriceUpload(
      [
        UNITS_HEADER,
        "a,x,Custom,1,crqa_batch_secs=0.5/60,crqa_batch_secs=Seconds",
        'b,x,Custom,1,"crqa_batch_secs=1/60; clip_count=2",',
      ].join("\n"),
      FIELDS,
    );

    expect(upload.errors).toEqual([]);
    expect(upload.newFields).toEqual([
      {
        field_key: "crqa_batch_secs",
        label: "Crqa batch secs",
        category: "other",
        unit: "second",
        rate_per: 60,
      },
      {
        field_key: "clip_count",
        label: "Clip count",
        category: "other",
        unit: "unit",
        rate_per: 1,
      },
    ]);
  });

  it("reads a new field's unit from its key when the file gives none", () => {
    const upload = parsePriceUpload(
      [
        UNITS_HEADER,
        'a,x,Custom,1,"image_count=0.04; web_fetch_requests=1/1000; video_frames=2",video_frames=frame',
      ].join("\n"),
      FIELDS,
    );

    expect(
      upload.newFields?.map((field) => [
        field.field_key,
        field.unit,
        field.category,
      ]),
    ).toEqual([
      ["image_count", "image", "image"],
      ["web_fetch_requests", "request", "request"],
      ["video_frames", "frame", "video"],
    ]);
  });

  it("takes a unit given on any row for a new key, and refuses two different ones", () => {
    const agreed = parsePriceUpload(
      [
        UNITS_HEADER,
        "a,x,Custom,1,crqa_clip=0.5,",
        "b,x,Custom,1,crqa_clip=0.4,crqa_clip=second",
        "c,x,Custom,1,crqa_clip=0.3,crqa_clip=seconds",
      ].join("\n"),
      FIELDS,
    );
    expect(agreed.errors).toEqual([]);
    expect(agreed.newFields?.map((field) => field.unit)).toEqual(["second"]);

    expect(
      parsePriceUpload(
        [
          UNITS_HEADER,
          "a,x,Custom,1,crqa_clip=0.5,crqa_clip=second",
          "b,x,Custom,1,crqa_clip=0.4,crqa_clip=minute",
        ].join("\n"),
        FIELDS,
      ).errors,
    ).toEqual([
      "Line 3 (b): crqa_clip has the unit minute, but Line 2 (a) gives it second. Use one unit for a new field.",
    ]);
  });

  it("refuses a unit Opik doesn't know, a unit for a key with no rate, and a new unit for a saved field", () => {
    const upload = parsePriceUpload(
      [
        UNITS_HEADER,
        "a,x,Custom,1,crqa_clip=0.5,crqa_clip=secs",
        "b,x,Custom,1,crqa_clip=0.5,other_key=second",
        'c,x,Custom,1,"web_search_requests=10/1000; VIDEO_DURATION_SECONDS=0.1","web_search_requests=second; video_duration_seconds=minute"',
        'd,x,Custom,1,"web_search_requests=10/1000; video_duration_seconds=0.1","web_search_requests=requests; video_duration_seconds=second"',
        "e,x,Custom,1,,crqa_clip=second",
      ].join("\n"),
      [...FIELDS, VIDEO],
    );

    expect(upload.errors).toEqual([
      "Line 2 (a): crqa_clip: 'secs' isn't a unit Opik knows. Use second, millisecond, minute, character, image, frame, request, token or unit.",
      "Line 3 (b): other_key has a unit but no rate.",
      "Line 4 (c): web_search_requests is quoted per request, so a file can't change its unit.",
      "Line 4 (c): video_duration_seconds is quoted per second, so a file can't change its unit.",
      "Line 6 (e): crqa_clip has a unit but no rate.",
    ]);
  });

  it("refuses units on a row the file leaves its rates out of, and on an alias", () => {
    const upload = parsePriceUpload(
      [
        "model,provider,priced_like,input_price_per_1m,custom_rate_units",
        "a,x,,1,web_search_requests=request",
        "b,x,gpt-4o,,web_search_requests=request",
      ].join("\n"),
      FIELDS,
    );

    expect(upload.errors).toEqual([
      "Line 2 (a): web_search_requests has a unit but no rate.",
      "Line 3 (b): an alias bills like the model it's priced like, so it can't have custom rates.",
    ]);
  });

  it("says once how many new fields a file adds past the limit", () => {
    const own = Array.from({ length: 8 }, (_, i): ModelPriceFieldDef => ({
      ...WEB_SEARCH,
      field_key: `own_${i}`,
      label: `Own ${i}`,
    }));
    const cellOf = (prefix: string) =>
      Array.from({ length: 14 }, (_, i) => `${prefix}_${i}=1`).join("; ");

    expect(
      parsePriceUpload(
        [
          CSV_HEADER,
          `a,x,Custom,1,"${cellOf("a")}"`,
          `b,x,Custom,1,"${cellOf("b")}"`,
          `c,x,Custom,1,"${cellOf("c")}"`,
          "d,x,Custom,1,d_0=1",
        ].join("\n"),
        [AUDIO, ...own],
      ).errors,
    ).toEqual([
      "This file adds 43 new custom fields, but your organization has 8 and the most is 50.",
    ]);
    expect(
      parsePriceUpload(
        [
          CSV_HEADER,
          `a,x,Custom,1,"${cellOf("a")}"`,
          `b,x,Custom,1,"${cellOf("b")}"`,
          `c,x,Custom,1,"${cellOf("c")}"`,
        ].join("\n"),
        [AUDIO, ...own],
      ).errors,
    ).toEqual([]);
  });

  it("reads the unit next to each rate in Export as JSON", () => {
    const upload = parsePriceUpload(
      JSON.stringify([
        {
          model: "acme",
          input_price_per_1m: "1",
          custom_rates: [
            {
              field_key: "crqa_clip",
              rate: "0.5",
              rate_per: 60,
              unit: "second",
            },
            {
              field_key: "web_search_requests",
              rate: "10",
              rate_per: 1000,
              unit: "image",
            },
          ],
        },
      ]),
      FIELDS,
    );

    expect(upload.errors).toEqual([
      "Row 1 (acme): web_search_requests is quoted per request, so a file can't change its unit.",
    ]);
    expect(upload.newFields).toEqual([
      expect.objectContaining({
        field_key: "crqa_clip",
        unit: "second",
        rate_per: 60,
      }),
    ]);
  });

  it("reads custom_rate_units in LiteLLM's format", () => {
    const upload = parsePriceUpload(
      JSON.stringify({
        "clip-model": {
          litellm_provider: "acme",
          custom_rates: { crqa_clip: 0.0083 },
          custom_rate_units: { crqa_clip: "seconds" },
        },
        "bad-unit": {
          custom_rates: { crqa_tts: 0.00001 },
          custom_rate_units: { crqa_tts: "chars" },
        },
        "no-rates": {
          input_cost_per_token: 0.000001,
          custom_rate_units: { crqa_tts: "character" },
        },
      }),
      FIELDS,
    );

    expect(upload.errors).toEqual([
      "bad-unit: crqa_tts: 'chars' isn't a unit Opik knows. Use second, millisecond, minute, character, image, frame, request, token or unit.",
      "no-rates: crqa_tts has a unit but no rate.",
    ]);
    expect(upload.newFields).toEqual([
      expect.objectContaining({
        field_key: "crqa_clip",
        unit: "second",
        rate_per: 1,
      }),
    ]);
    expect(upload.rows[0].custom_rates).toEqual([
      { field_key: "crqa_clip", rate: "0.0083" },
    ]);
  });

  it("leaves units out, with the rates, while custom rates are off", () => {
    const upload = parsePriceUpload(
      [UNITS_HEADER, "a,x,Custom,1,,crqa_clip=second"].join("\n"),
    );

    expect(upload.errors).toEqual([]);
    expect(upload.notes).toEqual([
      "Custom rates in the file aren't imported. Models keep the rates they have; change them in each model's drawer.",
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

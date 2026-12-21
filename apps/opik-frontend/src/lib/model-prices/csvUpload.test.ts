import { parsePriceCsv, parsePriceUpload } from "./csvUpload";

const HEADER =
  "model,provider,type,priced_like,input_price_per_1m,output_price_per_1m,cache_read_price_per_1m,cache_write_price_per_1m,last_updated_at";

describe("parsePriceCsv", () => {
  it("leaves the custom_rates column out and says so, keeping a row priced only by rates", () => {
    const upload = parsePriceCsv(
      [
        `${HEADER},custom_rates`,
        'gpt-4o,openai,Override,,2,,,,,"web_search_requests=10/1000; image_count=0.04/1"',
        "search-only,Any provider,Custom,,,,,,,web_search_requests=25/1000",
        "acme-llama,Any provider,Custom,,0.6,,,,,",
      ].join("\n"),
    );

    expect(upload.errors).toEqual([]);
    expect(upload.rows).toEqual([
      {
        model: "gpt-4o",
        provider: "openai",
        kind: "fixed",
        input_price: "2",
        output_price: null,
        cache_read_price: null,
        cache_write_price: null,
      },
      {
        model: "search-only",
        provider: "",
        kind: "fixed",
        input_price: null,
        output_price: null,
        cache_read_price: null,
        cache_write_price: null,
      },
      {
        model: "acme-llama",
        provider: "",
        kind: "fixed",
        input_price: "0.6",
        output_price: null,
        cache_read_price: null,
        cache_write_price: null,
      },
    ]);
    expect(upload.notes).toEqual([
      "Custom rates in the file aren't imported. Models keep the rates they have; change them in each model's drawer.",
    ]);
  });

  it("refuses custom rates on an alias, which bills like the model it's priced like", () => {
    const upload = parsePriceCsv(
      [
        `${HEADER},custom_rates`,
        "team-model,gateway,Alias,gpt-4o on openai,,,,,,web_search_requests=10/1000",
        "plain-alias,gateway,Alias,gpt-4o on openai,,,,,,",
      ].join("\n"),
      [
        {
          field_key: "web_search_requests",
          label: "Web searches",
          category: "request",
          unit: "request",
          rate_per: 1000,
        },
      ],
    );

    expect(upload.errors).toEqual([
      "Line 2 (team-model): an alias bills like the model it's priced like, so it can't have custom rates.",
    ]);
    expect(upload.rows.map((row) => row.model)).toEqual(["plain-alias"]);
  });

  it("reads back the rows Export as CSV writes", () => {
    const upload = parsePriceCsv(
      [
        HEADER,
        "gpt-4o,openai,Override,,2,8,1,,2026-11-25T10:00:00Z",
        "acme-llama,Any provider,Custom,,0.6,0.6,,,",
        "team-model,gateway,Alias,gpt-4o on openai,2,8,1,,",
        "bifrost/gpt-4o,Any provider,Alias,gpt-4o on the span's own provider,,,,,",
      ].join("\n"),
    );

    expect(upload.errors).toEqual([]);
    expect(upload.rows).toEqual([
      {
        model: "gpt-4o",
        provider: "openai",
        kind: "fixed",
        input_price: "2",
        output_price: "8",
        cache_read_price: "1",
        cache_write_price: null,
      },
      {
        model: "acme-llama",
        provider: "",
        kind: "fixed",
        input_price: "0.6",
        output_price: "0.6",
        cache_read_price: null,
        cache_write_price: null,
      },
      {
        model: "team-model",
        provider: "gateway",
        kind: "alias",
        alias_of: { model: "gpt-4o", provider: "openai" },
      },
      {
        model: "bifrost/gpt-4o",
        provider: "",
        kind: "alias",
        alias_of: { model: "gpt-4o" },
      },
    ]);
  });

  it("skips the built-in rows of an export instead of saving them as the organization's", () => {
    const upload = parsePriceCsv(
      [
        HEADER + ",note",
        "gpt-4o,openai,Override,,2,,,,,Contract rate",
        "claude-haiku-4-5,anthropic,Default,,1,5,,,,",
        "gpt-4o-mini,openai,default,,0.15,0.6,,,,",
      ].join("\n"),
    );

    expect(upload.errors).toEqual([]);
    expect(upload.rows).toEqual([
      {
        model: "gpt-4o",
        provider: "openai",
        kind: "fixed",
        input_price: "2",
        output_price: null,
        cache_read_price: null,
        cache_write_price: null,
        note: "Contract rate",
      },
    ]);
    expect(upload.notes).toEqual([
      "Skipped 2 rows of type Default: they use the built-in price. To set your own price, change the type to Override.",
    ]);
  });

  it("reads an empty cell as cleared and a missing column as kept", () => {
    const upload = parsePriceCsv(
      [
        "model,provider,input_price_per_1m,output_price_per_1m,note",
        "gpt-4o,openai,1.9,,",
      ].join("\n"),
    );

    expect(upload.rows).toEqual([
      {
        model: "gpt-4o",
        provider: "openai",
        kind: "fixed",
        input_price: "1.9",
        output_price: null,
        note: null,
      },
    ]);
  });

  it("reads Any provider in any case as no provider, like the drawer", () => {
    const upload = parsePriceCsv(
      "model,provider,input_price_per_1m\nacme-llama,any PROVIDER,1",
    );

    expect(upload.rows[0].provider).toBe("");
  });

  it("keeps tiny prices exact instead of turning them into 1e-7", () => {
    const upload = parsePriceCsv(
      "model,provider,input_price_per_1m\ncheap,acme,0.0000001",
    );

    expect(upload.rows[0].input_price).toBe("0.0000001");
  });

  it("reads the exponent Excel writes for small numbers", () => {
    const upload = parsePriceCsv(
      [
        "model,provider,input_price_per_1m,output_price_per_1m,cache_read_price_per_1m",
        "cheap,acme,1E-07,2.5e-3,1.5E+02",
        "tiny,acme,1.25E-12,0E+00,",
      ].join("\n"),
    );

    expect(upload.errors).toEqual([]);
    expect(
      upload.rows.map((row) => [
        row.input_price,
        row.output_price,
        row.cache_read_price,
      ]),
    ).toEqual([
      ["0.0000001", "0.0025", "150"],
      ["0.00000000000125", "0", null],
    ]);
  });

  it("still refuses a negative or absurd exponent", () => {
    const upload = parsePriceCsv(
      "model,provider,input_price_per_1m\nneg,acme,-1E-07\nhuge,acme,1E-400",
    );

    expect(upload.rows).toEqual([]);
    expect(upload.errors).toEqual([
      "Line 2 (neg): input_price_per_1m must be a number of dollars per 1M tokens, 0 or more.",
      "Line 3 (huge): input_price_per_1m must be a number of dollars per 1M tokens, 0 or more.",
    ]);
  });

  it("explains rows it can't use", () => {
    const upload = parsePriceCsv(
      [
        "model,provider,input_price_per_1m",
        "gpt-4o,openai,$2.50",
        ",openai,1",
        "nothing,openai,",
      ].join("\n"),
    );

    expect(upload.rows).toEqual([]);
    expect(upload.errors).toEqual([
      "Line 2 (gpt-4o): input_price_per_1m must be a number of dollars per 1M tokens, 0 or more.",
      "Line 3: model is empty.",
      "Line 4 (nothing): no price columns found.",
    ]);
  });

  it("refuses a column it doesn't know and suggests the one meant", () => {
    const upload = parsePriceCsv(
      [
        "model,provider,input_price_per_1m,ouput_price_per_1m,Cache Read Price Per 1M,colour,comments",
        "stg-test-typo,acme,1,2,0.5,red,x",
      ].join("\n"),
    );

    expect(upload.errors).toEqual([
      'Unknown column "ouput_price_per_1m". Did you mean "output_price_per_1m"?',
      'Unknown column "Cache Read Price Per 1M". Did you mean "cache_read_price_per_1m"?',
      'Unknown columns "colour", "comments". Remove them or rename them to one of: model, provider, type, priced_like, input_price_per_1m, output_price_per_1m, cache_read_price_per_1m, cache_write_price_per_1m, note, last_updated_at.',
    ]);
  });

  it("refuses a column that appears twice, and ignores the blank ones a trailing comma adds", () => {
    const upload = parsePriceCsv(
      "model,provider,note,input_price_per_1m,note,,\ngpt-5,openai,a,1,b,,",
    );

    expect(upload.errors).toEqual([
      'Column "note" appears more than once. Keep one.',
    ]);
  });

  it("reports unknown columns and every row error at once", () => {
    const upload = parsePriceCsv(
      [
        "model,provider,input_price_per_1m,colour",
        "bad,acme,abc,red",
        ",acme,1,blue",
        "fine,acme,1,green",
      ].join("\n"),
    );

    expect(upload.errors).toEqual([
      'Unknown column "colour". Remove it or rename it to one of: model, provider, type, priced_like, input_price_per_1m, output_price_per_1m, cache_read_price_per_1m, cache_write_price_per_1m, note, last_updated_at.',
      "Line 2 (bad): input_price_per_1m must be a number of dollars per 1M tokens, 0 or more.",
      "Line 3: model is empty.",
    ]);
    expect(upload.rows.map((row) => row.model)).toEqual(["fine"]);
  });

  it("names the file's own line when blank lines or quoted line breaks come first", () => {
    const upload = parsePriceCsv(
      [
        "model,provider,input_price_per_1m,note",
        "",
        'gpt-4o,openai,1,"Contract A,\r\nsigned"',
        "",
        ",openai,1,",
      ].join("\r\n"),
    );

    expect(upload.errors).toEqual(["Line 6: model is empty."]);
  });

  it("asks for a model column when the file is empty", () => {
    const expected = [
      'Expected a header row with a "model" column, like the one Export as CSV writes.',
    ];

    expect(parsePriceCsv("").errors).toEqual(expected);
    expect(parsePriceCsv("  \n\t\n").errors).toEqual(expected);
  });

  it("reads quoted fields with commas, quotes and line breaks", () => {
    const upload = parsePriceCsv(
      'model,provider,input_price_per_1m,note\r\n"acme, large",acme,1,"Contract ""A"",\nsigned"',
    );

    expect(upload.rows).toEqual([
      {
        model: "acme, large",
        provider: "acme",
        kind: "fixed",
        input_price: "1",
        note: 'Contract "A",\nsigned',
      },
    ]);
  });

  it("takes off the quote an export puts before a formula, and only that one", () => {
    const upload = parsePriceCsv(
      [
        "model,provider,input_price_per_1m,note",
        `'-acme,'@gateway,1,"'=HYPERLINK(""https://example.com"")"`,
        "quoted,acme,1,''=already quoted",
        "plain,acme,1,'not a formula",
      ].join("\n"),
    );

    expect(upload.errors).toEqual([]);
    expect(
      upload.rows.map(({ model, provider, note }) => ({
        model,
        provider,
        note,
      })),
    ).toEqual([
      {
        model: "-acme",
        provider: "@gateway",
        note: '=HYPERLINK("https://example.com")',
      },
      { model: "quoted", provider: "acme", note: "'=already quoted" },
      { model: "plain", provider: "acme", note: "'not a formula" },
    ]);
  });

  it("says when a quote is never closed", () => {
    expect(parsePriceCsv('model,input_price_per_1m\n"gpt-4o,1').errors).toEqual(
      ["This isn't valid CSV. A quote is opened but never closed."],
    );
  });

  it("asks for a model column", () => {
    expect(parsePriceCsv("name,price\ngpt-4o,2").errors).toEqual([
      'Expected a header row with a "model" column, like the one Export as CSV writes.',
    ]);
  });
});

describe("parsePriceUpload", () => {
  it("reads JSON in LiteLLM's format and anything else as CSV", () => {
    expect(
      parsePriceUpload('{ "gpt-5": { "input_cost_per_token": 0.000001 } }')
        .rows[0],
    ).toMatchObject({ model: "gpt-5", input_price: "1" });
    expect(
      parsePriceUpload("model,input_price_per_1m\ngpt-5,1").rows[0],
    ).toMatchObject({ model: "gpt-5", input_price: "1" });
  });

  it("reads the array Export as JSON writes like the CSV rows", () => {
    const upload = parsePriceUpload(
      JSON.stringify([
        { model: "gpt-5", provider: "openai", input_price_per_1m: 1.25 },
        { model: "", provider: "x", input_price_per_1m: "1" },
        { model: "team", priced_like: "gpt-5 on openai", note: null },
      ]),
    );
    expect(upload.rows).toEqual([
      {
        model: "gpt-5",
        provider: "openai",
        kind: "fixed",
        input_price: "1.25",
      },
      {
        model: "team",
        provider: "",
        kind: "alias",
        alias_of: { model: "gpt-5", provider: "openai" },
        note: null,
      },
    ]);
    expect(upload.errors).toEqual(["Row 2: model is empty."]);
    expect(
      parsePriceUpload(
        JSON.stringify([
          { model: "gpt-5", input_price_per_1m: "1", ouput_price_per_1m: "2" },
        ]),
      ).errors,
    ).toEqual([
      'Unknown field "ouput_price_per_1m". Did you mean "output_price_per_1m"?',
    ]);
    expect(parsePriceUpload("[1, 2]").errors).toEqual([
      'Expected the rows Export as JSON writes, like [{ "model": "gpt-5", "provider": "openai", "input_price_per_1m": "1.25" }].',
    ]);
  });

  it("reads a JSON key with spaces around it, like a CSV header", () => {
    const upload = parsePriceUpload(
      JSON.stringify([
        { " model": "acme", "provider ": "acme", "output_price_per_1m ": 2 },
      ]),
    );
    expect(upload.errors).toEqual([]);
    expect(upload.rows).toEqual([
      { model: "acme", provider: "acme", kind: "fixed", output_price: "2" },
    ]);
  });
});

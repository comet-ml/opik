import {
  appliedRateLookup,
  builtInLookup,
  builtInsOf,
  catalogEntriesOf,
  catalogTypeLabel,
  copySourceLookup,
  describePricedBy,
  effectivePrices,
  extraFields,
  filterCatalog,
  findBuiltIn,
  matchingNames,
  organizationListOf,
  priceFromTypeOf,
  providersOf,
  soleProviderOf,
  sortCatalog,
} from "./catalog";
import {
  blockingWarnings,
  describeBatchProblem,
  describePerToken,
  describeRowLimit,
  errorsForRow,
  followInheritedCache,
  overrideFields,
  problemsForRow,
  warningsOfUpload,
  replaceOne,
  upsertMany,
} from "./single";
import type { CatalogEntry } from "./catalog";
import type {
  ModelPriceCatalogEntry,
  ModelPriceRates,
  ModelPriceRow,
  PriceField,
} from "./types";

const builtIns = [
  {
    model: "gpt-5",
    provider: "openai",
    mode: "chat",
    input_price: "1.25",
    output_price: "10",
    cache_read_price: "0.125",
  },
  { model: "claude-haiku-4-5", provider: "anthropic", input_price: "1" },
];

const valuesOf = (lines: { field: PriceField; value: string }[]) =>
  Object.fromEntries(lines.map((line) => [line.field, line.value]));

const rows = [
  {
    id: "r1",
    model: "GPT-5",
    provider: "openai",
    kind: "fixed" as const,
    input_price: "1",
    last_updated_at: "2026-11-01T10:00:00Z",
  },
  {
    id: "r2",
    model: "acme-llama",
    provider: "",
    kind: "fixed" as const,
    input_price: "0.6",
    output_price: "0.6",
  },
  {
    id: "r3",
    model: "gpt-5",
    provider: "bifrost",
    kind: "alias" as const,
    alias_of: { model: "gpt-5", provider: "openai" },
  },
];

const rates = (
  prices: Partial<Record<PriceField, string>> = {},
): ModelPriceRates => ({
  input_price: null,
  output_price: null,
  cache_read_price: null,
  cache_write_price: null,
  ...prices,
});

const apiEntry = (
  entry: Pick<ModelPriceCatalogEntry, "model" | "provider" | "type"> &
    Partial<ModelPriceCatalogEntry>,
): ModelPriceCatalogEntry => ({
  mode: null,
  built_in: null,
  prices: rates(),
  alias_prices: null,
  row: null,
  ...entry,
});

const defaultOf = (model: string, provider: string, input = "1") =>
  apiEntry({
    model,
    provider,
    type: "default",
    built_in: rates({ input_price: input }),
    prices: rates({ input_price: input }),
  });

const GPT_5_PRICES = {
  input_price: "1",
  output_price: "10",
  cache_read_price: "0.125",
};

const API_ENTRIES = [
  apiEntry({
    model: "GPT-5",
    provider: "openai",
    type: "override",
    mode: "chat",
    built_in: rates({
      input_price: "1.25",
      output_price: "10",
      cache_read_price: "0.125",
    }),
    prices: rates(GPT_5_PRICES),
    row: rows[0],
  }),
  apiEntry({
    model: "acme-llama",
    provider: "",
    type: "custom",
    prices: rates({ input_price: "0.6", output_price: "0.6" }),
    row: rows[1],
  }),
  apiEntry({
    model: "gpt-5",
    provider: "bifrost",
    type: "alias",
    alias_prices: rates(GPT_5_PRICES),
    row: rows[2],
  }),
  apiEntry({
    model: "claude-haiku-4-5",
    provider: "anthropic",
    type: "default",
    built_in: rates({ input_price: "1" }),
    prices: rates({ input_price: "1" }),
  }),
];

describe("catalogTypeLabel", () => {
  it("names a built-in price Opik and anything the organization saved Custom, and a type a newer backend adds by its own name", () => {
    expect(
      ["default", "override", "custom", "alias"].map(catalogTypeLabel),
    ).toEqual(["Opik", "Custom", "Custom", "Custom"]);
    expect(catalogTypeLabel("shared")).toBe("Shared");
  });
});

describe("catalogEntriesOf", () => {
  const catalog = catalogEntriesOf(API_ENTRIES);
  const byModel = (model: string, provider: string) =>
    catalog.find(
      (entry) => entry.model === model && entry.provider === provider,
    )!;

  it("takes each entry's type, prices, row and mode as the backend sends them, in its order", () => {
    expect(catalog.map((entry) => [entry.model, entry.type])).toEqual([
      ["GPT-5", "override"],
      ["acme-llama", "custom"],
      ["gpt-5", "alias"],
      ["claude-haiku-4-5", "default"],
    ]);
    expect(byModel("GPT-5", "openai")).toEqual({
      key: "gpt-5|openai",
      model: "GPT-5",
      provider: "openai",
      type: "override",
      mode: "chat",
      builtIn: {
        model: "GPT-5",
        provider: "openai",
        mode: "chat",
        input_price: "1.25",
        output_price: "10",
        cache_read_price: "0.125",
      },
      row: rows[0],
      prices: GPT_5_PRICES,
      lastUpdatedAt: "2026-11-01T10:00:00Z",
    });
  });

  it("gives custom and alias entries no built-in price, and an alias the prices it follows", () => {
    expect(byModel("acme-llama", "").builtIn).toBeUndefined();
    expect(byModel("acme-llama", "").prices).toEqual({
      input_price: "0.6",
      output_price: "0.6",
    });
    expect(byModel("gpt-5", "bifrost")).toMatchObject({
      builtIn: undefined,
      prices: {},
      aliasPrices: GPT_5_PRICES,
    });
  });

  it("shows no alias price when the backend sends none", () => {
    const [alias] = catalogEntriesOf([
      apiEntry({
        model: "x",
        provider: "",
        type: "alias",
        row: {
          model: "x",
          provider: "",
          kind: "alias",
          alias_of: { model: "gpt-5" },
        },
      }),
    ]);
    expect(alias.aliasPrices).toBeUndefined();
  });

  it("keeps a free price of 0 and leaves out the rates the backend sends as null", () => {
    const [free] = catalogEntriesOf([
      apiEntry({
        model: "gpt-5",
        provider: "openai",
        type: "override",
        built_in: rates({ input_price: "1.25", cache_read_price: "0.125" }),
        prices: rates({
          input_price: "0",
          output_price: "0",
          cache_read_price: "0",
        }),
      }),
    ]);
    expect(free.prices).toEqual({
      input_price: "0",
      output_price: "0",
      cache_read_price: "0",
    });
  });

  it("dates an entry by its row's last update, or its creation", () => {
    const [created] = catalogEntriesOf([
      apiEntry({
        model: "m",
        provider: "",
        type: "custom",
        row: {
          model: "m",
          provider: "",
          kind: "fixed",
          created_at: "2026-10-01T10:00:00Z",
        },
      }),
    ]);
    expect(created.lastUpdatedAt).toBe("2026-10-01T10:00:00Z");
    expect(byModel("claude-haiku-4-5", "anthropic").lastUpdatedAt).toBe(
      undefined,
    );
  });

  it("keeps the key of a model when its default price gets overridden", () => {
    const [before] = catalogEntriesOf([
      defaultOf("claude-haiku-4-5", "anthropic"),
    ]);
    const [after] = catalogEntriesOf([
      apiEntry({
        model: "Claude-Haiku-4-5",
        provider: "anthropic",
        type: "override",
        built_in: rates({ input_price: "1" }),
        prices: rates({ input_price: "2" }),
        row: {
          model: "Claude-Haiku-4-5",
          provider: "anthropic",
          kind: "fixed",
          input_price: "2",
        },
      }),
    ]);
    expect(after.key).toBe(before.key);
  });

  it("names the organization's row that prices a default's spans", () => {
    const [entry] = catalogEntriesOf([
      {
        ...defaultOf("gpt-4o", "azure", "2.5"),
        prices: rates({ input_price: "1" }),
        priced_by: { model: "gpt-4o", provider: "" },
      },
    ]);

    expect(entry).toMatchObject({
      type: "default",
      prices: { input_price: "1" },
      builtIn: { input_price: "2.5" },
      pricedBy: { model: "gpt-4o", provider: "" },
    });
    expect(describePricedBy(entry.pricedBy!)).toBe(
      "Priced by your row gpt-4o (Any provider)",
    );
    expect(
      catalogEntriesOf([defaultOf("gpt-4o", "azure")])[0],
    ).not.toHaveProperty("pricedBy");
  });

  it("marks a model Opik bills per second or per character, not one with token prices", () => {
    const entryOf = (model: string, mode: string, input: string) =>
      apiEntry({
        model,
        provider: "openai",
        type: "default",
        mode,
        built_in: rates({ input_price: input, output_price: input }),
        prices: rates({ input_price: input, output_price: input }),
      });
    const [video, speech, tokenSpeech, chat] = catalogEntriesOf([
      entryOf("sora-2", "video_generation", "0"),
      entryOf("tts-1", "audio_speech", "0"),
      entryOf("gpt-4o-mini-tts", "audio_speech", "0.6"),
      entryOf("free-chat", "chat", "0"),
    ]);

    expect(video.billedPer).toBe("second");
    expect(speech.billedPer).toBe("character");
    expect(tokenSpeech).not.toHaveProperty("billedPer");
    expect(chat).not.toHaveProperty("billedPer");
  });

  it("gives an alias its own key next to a model of the same name", () => {
    const keys = catalogEntriesOf([
      defaultOf("gpt-5", "openai"),
      apiEntry({
        model: "gpt-5",
        provider: "openai",
        type: "alias",
        row: {
          model: "gpt-5",
          provider: "openai",
          kind: "alias",
          alias_of: { model: "claude-haiku-4-5", provider: "anthropic" },
        },
      }),
    ]).map((entry) => entry.key);
    expect(keys).toEqual(["gpt-5|openai", "alias:gpt-5|openai"]);
  });

  it("marks an alias whose spans fall back to a built-in price in the catalog", () => {
    const aliasOf = (model: string, provider: string) =>
      apiEntry({
        model,
        provider,
        type: "alias",
        row: {
          model,
          provider,
          kind: "alias",
          alias_of: { model: "gpt-5", provider: "openai" },
        },
      });
    const aliases = catalogEntriesOf([
      aliasOf("openai/gpt-4o-mini", "openrouter"),
      aliasOf("team-mini", "gateway"),
      defaultOf("gpt-4o-mini", "openai"),
    ]).filter((entry) => entry.type === "alias");

    expect(aliases.map((entry) => entry.shadowsBuiltIn)).toEqual([
      true,
      undefined,
    ]);
  });
});

describe("organizationListOf", () => {
  it("takes the version and the rows in the catalog's order", () => {
    expect(organizationListOf({ version: 7, entries: API_ENTRIES })).toEqual({
      version: 7,
      rows,
    });
  });

  it("has no rows when the catalog lists only built-in prices", () => {
    expect(
      organizationListOf({
        version: 0,
        entries: [defaultOf("gpt-5", "openai")],
      }),
    ).toEqual({ version: 0, rows: [] });
  });

  it("carries the organization's priced fields and whether custom rates are on", () => {
    const field = {
      field_key: "web_search_requests",
      label: "Web searches",
      category: "request" as const,
      unit: "request" as const,
      rate_per: 1000,
    };
    expect(
      organizationListOf({
        version: 7,
        entries: API_ENTRIES,
        fields: [field],
        built_in_fields: [],
      }),
    ).toEqual({
      version: 7,
      rows,
      fields: [field],
      built_in_fields: [],
    });
  });
});

describe("builtInsOf", () => {
  it("lists the built-in base of every entry that has one, under the entry's name", () => {
    expect(
      builtInsOf(catalogEntriesOf(API_ENTRIES)).map((price) => [
        price.model,
        price.input_price,
      ]),
    ).toEqual([
      ["GPT-5", "1.25"],
      ["claude-haiku-4-5", "1"],
    ]);
  });

  it("finds a row's built-in base from the catalog, as the history and the preview do", () => {
    const builtInOf = builtInLookup(builtInsOf(catalogEntriesOf(API_ENTRIES)));

    expect(
      builtInOf({ model: "gpt-5", provider: "openai", kind: "fixed" }),
    ).toMatchObject({ input_price: "1.25", output_price: "10" });
    expect(
      builtInOf({ model: "acme-llama", provider: "", kind: "fixed" }),
    ).toBeUndefined();
  });
});

describe("effectivePrices", () => {
  it("prices a free row's unset cache rates at 0, as the backend charges them", () => {
    const [builtIn] = builtIns;
    expect(
      effectivePrices(builtIn, {
        model: "gpt-5",
        provider: "openai",
        kind: "fixed",
        input_price: "0",
        output_price: "0",
      }),
    ).toEqual({
      input_price: "0",
      output_price: "0",
      cache_read_price: "0",
    });
    expect(
      effectivePrices(builtIn, {
        model: "gpt-5",
        provider: "openai",
        kind: "fixed",
        input_price: "0",
        cache_read_price: "0.1",
      }).cache_read_price,
    ).toBe("0.1");
  });

  it("gives an alias no prices of its own", () => {
    expect(effectivePrices(builtIns[0], rows[2])).toEqual({});
  });
});

describe("filtering and sorting the catalog", () => {
  const catalog = catalogEntriesOf(API_ENTRIES);
  const byModel = (model: string, provider: string) =>
    catalog.find(
      (entry) => entry.model === model && entry.provider === provider,
    )!;

  it("counts the extra price fields beyond input and output", () => {
    expect(extraFields(byModel("GPT-5", "openai"))).toEqual([
      "cache_read_price",
    ]);
  });

  const models = (entries: { model: string }[]) =>
    entries.map((entry) => entry.model);
  const is = (field: string, value: string) => ({
    field,
    operator: "=",
    value,
  });

  it("filters by search, provider and type, and sorts by model", () => {
    expect(models(filterCatalog(catalog, { search: "LLAMA" }))).toEqual([
      "acme-llama",
    ]);
    expect(
      models(
        filterCatalog(catalog, { filters: [is("provider", "anthropic")] }),
      ),
    ).toEqual(["claude-haiku-4-5"]);
    expect(
      models(filterCatalog(catalog, { filters: [is("type", "Custom")] })),
    ).toEqual(["acme-llama"]);
    expect(
      models(filterCatalog(catalog, { filters: [is("type", "alias")] })),
    ).toEqual(["gpt-5"]);
    expect(
      models(filterCatalog(catalog, { filters: [is("type", "not_default")] })),
    ).not.toContain("claude-haiku-4-5");
    expect(
      filterCatalog(catalog, { filters: [is("type", "Not default")] }),
    ).toHaveLength(3);
    expect(
      filterCatalog(catalog, { filters: [is("type", "Your organization's")] }),
    ).toHaveLength(3);
    expect(
      models(
        filterCatalog(catalog, {
          filters: [is("type", "Your model")],
        }),
      ),
    ).toEqual(["acme-llama"]);
    expect(sortCatalog(catalog, "desc")[0].model).toBe("GPT-5");
  });

  it("counts a default one of the organization's rows prices as not default", () => {
    const priced = catalogEntriesOf([
      {
        ...defaultOf("gpt-4o", "azure"),
        priced_by: { model: "gpt-4o", provider: "" },
      },
      defaultOf("gpt-4o-mini", "azure"),
    ]);

    expect(
      models(filterCatalog(priced, { filters: [is("type", "Not default")] })),
    ).toEqual(["gpt-4o"]);
    expect(
      models(filterCatalog(priced, { filters: [is("type", "Default")] })),
    ).toEqual(["gpt-4o-mini"]);
  });

  it("lists and filters a default one of the organization's rows prices as that row's type", () => {
    const priced = catalogEntriesOf([
      apiEntry({
        model: "gpt-4o-mini",
        provider: "openai",
        type: "override",
        row: { model: "gpt-4o-mini", provider: "openai", kind: "fixed" },
      }),
      {
        ...defaultOf("gpt-4o-mini-2024-07-18", "openai"),
        priced_by: { model: "gpt-4o-mini", provider: "openai" },
      },
      defaultOf("gpt-4o", "openai"),
    ]);

    expect(priced[1].pricedByType).toBe("override");
    expect(priceFromTypeOf(priced[1])).toBe("override");
    expect(
      models(filterCatalog(priced, { filters: [is("type", "Your price")] })),
    ).toEqual(["gpt-4o-mini", "gpt-4o-mini-2024-07-18"]);
    expect(
      models(filterCatalog(priced, { filters: [is("type", "Opik")] })),
    ).toEqual(["gpt-4o"]);
  });

  it("treats two values of one filter as either, and different filters as both", () => {
    expect(
      models(
        filterCatalog(catalog, {
          filters: [is("provider", "anthropic"), is("provider", "bifrost")],
        }),
      ),
    ).toEqual(["gpt-5", "claude-haiku-4-5"]);
    expect(
      models(
        filterCatalog(catalog, {
          filters: [is("provider", "openai"), is("type", "Default")],
        }),
      ),
    ).toEqual([]);
  });

  it("finds rows without a provider through the Any provider option", () => {
    expect(providersOf(catalog)).toEqual([
      "Any provider",
      "anthropic",
      "bifrost",
      "openai",
    ]);
    expect(
      models(
        filterCatalog(catalog, { filters: [is("provider", "Any provider")] }),
      ),
    ).toEqual(["acme-llama"]);
  });

  it("filters by price per 1M tokens and by having cache prices", () => {
    expect(
      models(
        filterCatalog(catalog, {
          filters: [{ field: "input_price", operator: ">=", value: "1" }],
        }),
      ),
    ).toEqual(["GPT-5", "claude-haiku-4-5"]);
    expect(
      models(
        filterCatalog(catalog, {
          filters: [
            { field: "cache_prices", operator: "is_not_empty", value: "" },
          ],
        }),
      ),
    ).toEqual(["GPT-5"]);
  });

  it("lists the organization's own prices before the defaults, in both directions", () => {
    const mixed = catalogEntriesOf([
      defaultOf("aaa-default", "openai"),
      ...API_ENTRIES,
      defaultOf("zzz-default", "openai"),
    ]);
    expect(models(sortCatalog(mixed, "asc"))).toEqual([
      "acme-llama",
      "gpt-5",
      "GPT-5",
      "aaa-default",
      "claude-haiku-4-5",
      "zzz-default",
    ]);
    expect(models(sortCatalog(mixed, "desc"))).toEqual([
      "GPT-5",
      "gpt-5",
      "acme-llama",
      "zzz-default",
      "claude-haiku-4-5",
      "aaa-default",
    ]);
  });

  it("sorts by the input or output price the table shows, an alias by its target's, with no price last both ways", () => {
    const entryOf = (
      model: string,
      prices: Partial<Record<PriceField, string>>,
      extra: Partial<CatalogEntry> = {},
    ): CatalogEntry => ({
      key: model,
      model,
      provider: "openai",
      type: "default",
      prices,
      ...extra,
    });
    const priced = [
      entryOf("mid", { input_price: "2", output_price: "8" }),
      entryOf("video", { input_price: "9" }, { billedPer: "second" }),
      entryOf("cheap", { input_price: "0.5", output_price: "1" }),
      entryOf(
        "alias",
        {},
        {
          type: "alias",
          row: {
            model: "alias",
            provider: "openai",
            kind: "alias",
            alias_of: { model: "cheap" },
          },
          aliasPrices: { input_price: "1" },
        },
      ),
      entryOf("free", { input_price: "0", output_price: "0" }),
      entryOf("unpriced", {}),
    ];

    expect(
      models(sortCatalog(priced, "asc", undefined, "input_price")),
    ).toEqual(["free", "cheap", "alias", "mid", "unpriced", "video"]);
    expect(
      models(sortCatalog(priced, "desc", undefined, "input_price")),
    ).toEqual(["mid", "alias", "cheap", "free", "unpriced", "video"]);
    expect(models(sortCatalog(priced, "asc", "che", "output_price"))).toEqual([
      "free",
      "cheap",
      "mid",
      "alias",
      "unpriced",
      "video",
    ]);
  });

  it("ranks the exact name, then the same name behind a prefix, then names that start with the search", () => {
    const searchable = catalogEntriesOf([
      defaultOf("azure/gpt-5", "azure"),
      defaultOf("gpt-5-mini", "openai"),
      defaultOf("gpt-5", "openai"),
      defaultOf("my-gpt-5", "x"),
    ]);
    const found = filterCatalog(searchable, { search: "gpt-5" });
    expect(models(sortCatalog(found, "asc", "gpt-5"))).toEqual([
      "gpt-5",
      "azure/gpt-5",
      "gpt-5-mini",
      "my-gpt-5",
    ]);
  });
});

describe("saving one model", () => {
  const list = { version: 7, rows };

  it("adds a new row at the end and reports its index", () => {
    const save = replaceOne(list, undefined, {
      model: "new",
      provider: "",
      kind: "fixed",
      input_price: "2.00",
    });
    expect(save.index).toBe(3);
    expect(save.request.expected_version).toBe(7);
    expect(save.request.rows[3]).toEqual({
      model: "new",
      provider: "",
      kind: "fixed",
      input_price: "2",
    });
  });

  it("replaces the edited row where it was and removes a restored one", () => {
    const edited = replaceOne(list, rows[1], {
      ...rows[1],
      input_price: "0.5",
    });
    expect(edited.index).toBe(1);
    expect(edited.request.rows).toHaveLength(3);
    expect(edited.request.rows[1].input_price).toBe("0.5");
    const removed = replaceOne(list, rows[0], undefined);
    expect(removed.index).toBe(-1);
    expect(removed.request.rows.map((row) => row.model)).toEqual([
      "acme-llama",
      "gpt-5",
    ]);
  });

  it("leaves out a cache price of 0 that a free input implies", () => {
    expect(
      overrideFields(builtIns[0], {
        input_price: "0",
        output_price: "0",
        cache_read_price: "0",
      }),
    ).toEqual({ input_price: "0", output_price: "0" });
    expect(
      overrideFields(builtIns[0], { input_price: "1", cache_read_price: "0" }),
    ).toEqual({ input_price: "1", cache_read_price: "0" });
  });

  it("keeps a cache price a free input would otherwise make 0, even at the built-in price", () => {
    expect(
      overrideFields(builtIns[0], {
        input_price: "0",
        output_price: "0",
        cache_read_price: "0.125",
      }),
    ).toEqual({
      input_price: "0",
      output_price: "0",
      cache_read_price: "0.125",
    });
  });

  it("sends back a saved price the user left as it was, even at the built-in price", () => {
    const saved = {
      model: "gpt-5",
      provider: "openai",
      kind: "fixed" as const,
      input_price: "1",
      cache_read_price: "0.125",
    };
    expect(
      overrideFields(
        builtIns[0],
        { input_price: "1", output_price: "10", cache_read_price: "0.125" },
        saved,
      ),
    ).toEqual({ input_price: "1", cache_read_price: "0.125" });
    expect(
      overrideFields(
        builtIns[0],
        { input_price: "1", cache_read_price: "0.125" },
        { ...saved, cache_read_price: "0.5" },
      ),
    ).toEqual({ input_price: "1" });
  });

  it("keeps only the prices that differ from the built-in ones", () => {
    expect(
      overrideFields(builtIns[0], {
        input_price: "1.250",
        output_price: "8",
        cache_read_price: "",
      }),
    ).toEqual({ output_price: "8" });
  });

  it("turns a cache box still holding the built-in price to 0 once input is free", () => {
    const lines = [
      { field: "input_price" as const, value: "0", edited: true },
      { field: "output_price" as const, value: "0", edited: true },
      { field: "cache_read_price" as const, value: "0.125" },
    ];

    const followed = followInheritedCache(lines, builtIns[0]);

    expect(followed[2].value).toBe("0");
    expect(overrideFields(builtIns[0], valuesOf(followed))).toEqual({
      input_price: "0",
      output_price: "0",
    });
  });

  it("gives the cache box the built-in price back when input stops being free", () => {
    const lines = [
      { field: "input_price" as const, value: "2", edited: true },
      { field: "cache_read_price" as const, value: "0" },
    ];

    expect(followInheritedCache(lines, builtIns[0])[1].value).toBe("0.125");
  });

  it("leaves a cache price the user typed, the saved row sets, or an empty box alone", () => {
    const saved = {
      model: "gpt-5",
      provider: "openai",
      kind: "fixed" as const,
      input_price: "0",
      cache_read_price: "0.125",
    };
    const typed = [
      { field: "input_price" as const, value: "0", edited: true },
      { field: "cache_read_price" as const, value: "0.125", edited: true },
    ];
    const fromSaved = [
      { field: "input_price" as const, value: "0", edited: true },
      { field: "cache_read_price" as const, value: "0.125" },
    ];
    const empty = [
      { field: "input_price" as const, value: "0", edited: true },
      { field: "cache_read_price" as const, value: "" },
    ];

    expect(followInheritedCache(typed, builtIns[0])).toEqual(typed);
    expect(followInheritedCache(fromSaved, builtIns[0], saved)).toEqual(
      fromSaved,
    );
    expect(followInheritedCache(empty, builtIns[0])).toEqual(empty);
  });

  it("upserts uploaded rows by model and provider and says where they landed", () => {
    const { request, positions } = upsertMany(list, [
      { model: "gpt-5", provider: "OpenAI", kind: "fixed", input_price: "0.9" },
      { model: "fresh", provider: "x", kind: "fixed", output_price: "3" },
    ]);
    expect(request.rows).toHaveLength(4);
    expect(request.rows[0].input_price).toBe("0.9");
    expect(request.rows[3].model).toBe("fresh");
    expect(positions).toEqual([0, 3]);
  });

  it("lets an uploaded spelling of a saved model replace it instead of adding a second row", () => {
    const { request, positions, duplicates } = upsertMany(list, [
      {
        model: "openai/gpt-5",
        provider: "openai",
        kind: "fixed",
        input_price: "0.9",
      },
    ]);
    expect(duplicates).toEqual([]);
    expect(request.rows).toHaveLength(3);
    expect(request.rows[0]).toMatchObject({
      model: "openai/gpt-5",
      provider: "openai",
      input_price: "0.9",
    });
    expect(positions).toEqual([0]);
  });

  it("tells the rows an upload changes from the ones it leaves as saved", () => {
    const { positions, changedPositions } = upsertMany(list, [
      { ...rows[0] },
      { ...rows[1], input_price: "0.5" },
      { model: "fresh", provider: "x", kind: "fixed", input_price: "1" },
    ]);
    expect(positions).toEqual([0, 1, 3]);
    expect(changedPositions).toEqual([1, 3]);
  });

  it("reports two spellings of one model in the same upload", () => {
    const { duplicates } = upsertMany(list, [
      { model: "gpt-4o", provider: "openai", kind: "fixed", input_price: "1" },
      {
        model: "openai/gpt-4o",
        provider: "openai",
        kind: "fixed",
        input_price: "2",
      },
    ]);
    expect(duplicates).toEqual([
      "openai/gpt-4o on openai prices the same spans as gpt-4o on openai. Keep one of them.",
    ]);
  });

  it("reports a model uploaded twice instead of keeping the last row", () => {
    const { duplicates } = upsertMany(list, [
      { model: "dup", provider: "acme", kind: "fixed", input_price: "1" },
      { model: "fresh", provider: "x", kind: "fixed", input_price: "1" },
      { model: " DUP", provider: "Acme", kind: "fixed", input_price: "3" },
      { model: "dup", provider: "acme", kind: "fixed", input_price: "4" },
    ]);
    expect(duplicates).toEqual([
      "dup on acme appears more than once. Keep one row per model and provider.",
    ]);
  });

  it("explains the row limit with the saved and the new rows", () => {
    const fresh = (count: number) =>
      Array.from({ length: count }, (_, i) => ({
        model: `bulk-${i}`,
        provider: "acme",
        kind: "fixed" as const,
        input_price: "1",
      }));
    const tooMany = upsertMany(list, fresh(998)).request;

    expect(describeRowLimit(list, tooMany)).toBe(
      "The price list can hold at most 1,000 models. With this update it would have 1,001: 3 saved now and 998 new.",
    );
    expect(
      describeRowLimit(list, upsertMany(list, fresh(997)).request),
    ).toBeUndefined();
  });

  it("keeps the warnings of changed rows, of the whole list, and the new ones of rows left as saved", () => {
    const warnings = [
      { row: 1, field: "provider", code: "a", message: "saved row, as before" },
      {
        row: 2,
        field: "alias_of.provider",
        code: "b",
        message: "saved row, new",
      },
      { row: 3, field: "provider", code: "a", message: "changed row" },
      { row: null, field: null, code: "c", message: "list" },
    ];
    const savedWarnings = [
      { row: 1, field: "provider", code: "a", message: "saved row, as before" },
      { row: 3, field: "provider", code: "a", message: "changed row" },
    ];
    expect(
      warningsOfUpload(warnings, savedWarnings, [0, 3]).map((p) => p.message),
    ).toEqual(["saved row, new", "changed row", "list"]);
  });

  it("shows the built-in per-token price when a field falls back to it", () => {
    expect(describePerToken("13.1", "20")).toBe("= 0.0000131 / tok");
    expect(describePerToken("", "2.5")).toBe("= 0.0000025 / tok (built-in)");
    expect(describePerToken("", undefined)).toBe("= no price");
    expect(describePerToken("", "0", "input is free")).toBe(
      "= 0 / tok (input is free)",
    );
  });

  it("shows nothing while the typed price is not a number yet", () => {
    expect(describePerToken("1.2.3", "2.5")).toBe("");
    expect(describePerToken("-1", "2.5")).toBe("");
    expect(describePerToken("abc", undefined)).toBe("");
  });

  it("never asks to confirm an unpriced provider or a missing built-in price", () => {
    const warnings = [
      { row: 0, field: "provider", code: "provider_unpriced", message: "a" },
      { row: 0, field: "model", code: "no_base", message: "b" },
      {
        row: 0,
        field: "input_price",
        code: "price_out_of_range",
        message: "c",
      },
      { row: 0, field: "model", code: "shadows_builtin", message: "d" },
    ];
    expect(blockingWarnings(warnings).map((w) => w.code)).toEqual([
      "price_out_of_range",
      "shadows_builtin",
    ]);
  });

  it("never asks to confirm a name_normalized note", () => {
    const warnings = [
      { row: 0, field: "model", code: "name_normalized", message: "a" },
      { row: 0, field: "model", code: "shadows_builtin", message: "b" },
    ];
    expect(blockingWarnings(warnings).map((w) => w.code)).toEqual([
      "shadows_builtin",
    ]);
  });

  it("names the model and the field in a batch problem", () => {
    const uploaded = [
      { model: "gpt-5", provider: "openai", kind: "fixed" as const },
      { model: "acme", provider: "", kind: "fixed" as const },
    ];
    const explain = (problem: object) =>
      describeBatchProblem(
        { row: 0, field: null, code: "x", message: "", ...problem },
        uploaded,
      );

    expect(
      explain({
        field: "input_price",
        code: "price_too_high",
        message: "input_price is over 100000 per 1M tokens",
      }),
    ).toBe(
      "gpt-5 on openai: Input price is over $100,000 per 1M tokens. Prices in the file are per token.",
    );
    expect(
      explain({
        row: 1,
        field: "cache_read_price",
        code: "price_out_of_range",
        message:
          "25 per 1M tokens is far from the built-in 2.5: prices are per 1M tokens, not per token",
      }),
    ).toBe(
      "acme on any provider: Cache read price $25 per 1M tokens is far from the built-in $2.5. Prices in the file are per token.",
    );
    expect(
      explain({
        field: "output_price",
        code: "negative_price",
        message: "output_price can't be negative",
      }),
    ).toBe("gpt-5 on openai: Output price can't be negative");
    expect(
      explain({ field: "model", code: "duplicate_row", message: "Twice" }),
    ).toBe("gpt-5 on openai: Twice");
    expect(
      explain({ row: null, code: "too_many_rows", message: "Too many" }),
    ).toBe("Too many");
  });

  it("names a rate far from its saved one by its field's label and unit", () => {
    const fields = [
      {
        field_key: "video_duration_seconds",
        label: "Video seconds",
        category: "video" as const,
        unit: "second" as const,
        rate_per: 1,
        built_in: true,
      },
      {
        field_key: "audio_input_tokens",
        label: "Audio input tokens",
        category: "audio" as const,
        unit: "token" as const,
        rate_per: 1_000_000,
        built_in: true,
      },
    ];
    const explain = (message: string) =>
      describeBatchProblem(
        {
          row: 0,
          field: "custom_rates[0].rate",
          code: "far_from_saved",
          message,
        },
        [{ model: "sora-2", provider: "openai", kind: "fixed" as const }],
        fields,
      );

    expect(
      explain(
        "The video_duration_seconds rate changed from 0.25 to 0.0083333333, under a third of the saved rate",
      ),
    ).toBe(
      "sora-2 on openai: Video seconds changed from $0.25 to $0.0083333333 per second, under a third of the saved rate.",
    );
    expect(
      explain(
        "The audio_input_tokens rate changed from 40 to 1200, over 3 times the saved rate",
      ),
    ).toBe(
      "sora-2 on openai: Audio input tokens changed from $40 to $1,200 per 1M tok, over 3 times the saved rate.",
    );
    expect(
      explain(
        "The unknown_key rate changed from 1 to 9, over 3 times the saved rate",
      ),
    ).toBe(
      "sora-2 on openai: The unknown_key rate changed from 1 to 9, over 3 times the saved rate",
    );
  });

  it("keeps the problems of the saved row and of the whole list", () => {
    const problems = [
      { row: 0, field: "input_price", code: "a", message: "first" },
      { row: 2, field: "input_price", code: "b", message: "mine" },
      { row: null, field: null, code: "c", message: "list" },
    ];
    expect(problemsForRow(problems, 2).map((p) => p.message)).toEqual([
      "mine",
      "list",
    ]);
  });

  it("keeps the errors of other rows too, named after the row they are on", () => {
    const rows = [
      { model: "gpt-5", provider: "openai", kind: "fixed" as const },
      {
        model: "team-model",
        provider: "gateway",
        kind: "alias" as const,
        alias_of: { model: "acme" },
      },
    ];
    const errors = [
      {
        row: 1,
        field: "alias_of",
        code: "alias_target_unpriced",
        message: "Neither the built-in prices nor these rows price 'acme'",
      },
      { row: 0, field: "input_price", code: "a", message: "mine" },
      { row: 7, field: null, code: "b", message: "no such row" },
    ];

    expect(errorsForRow(errors, 0, rows)).toEqual([
      {
        row: null,
        field: null,
        code: "alias_target_unpriced",
        message:
          "team-model on gateway is priced like acme. Delete or change that alias first.",
      },
      errors[1],
      { row: null, field: null, code: "b", message: "no such row" },
    ]);
    expect(
      errorsForRow(errors, -1, rows).map((error) => error.message),
    ).toEqual([
      "team-model on gateway is priced like acme. Delete or change that alias first.",
      "gpt-5 on openai: mine",
      "no such row",
    ]);
  });
});

describe("builtInLookup", () => {
  it("finds a row's built-in price by model and provider, ignoring case and spaces", () => {
    const first = { model: "gpt-4o", provider: "openai", input_price: "2.5" };
    const later = { model: "GPT-4o", provider: "openai", input_price: "9" };
    const builtInOf = builtInLookup([first, later]);

    expect(
      builtInOf({ model: " GPT-4O ", provider: "OpenAI", kind: "fixed" }),
    ).toBe(first);
    expect(
      builtInOf({ model: "gpt-4o", provider: "azure", kind: "fixed" }),
    ).toBeUndefined();
  });

  it("finds the built-in of a row saved without the name's provider prefix", () => {
    const azure = {
      model: "azure/gpt-4o",
      provider: "azure",
      input_price: "2.5",
    };

    expect(
      builtInLookup([azure])({
        model: "gpt-4o",
        provider: "azure",
        kind: "fixed",
      }),
    ).toBe(azure);
    expect(findBuiltIn([azure], "gpt-4o", "azure")).toBe(azure);
  });

  describe("a row named with a vendor prefix on an aggregator", () => {
    const aggregatorBuiltIns = [
      {
        model: "gpt-4o-mini",
        provider: "openai",
        input_price: "0.15",
        output_price: "0.6",
      },
      {
        model: "groq/openai/gpt-4o-mini",
        provider: "groq",
        input_price: "0.15",
        output_price: "0.6",
      },
    ];
    const row = {
      model: "openai/gpt-4o-mini",
      provider: "groq",
      kind: "fixed" as const,
      output_price: "0.5",
    };

    it("finds the vendor's built-in price when the aggregator has the same rates without the cache one", () => {
      const [vendor, aggregator] = aggregatorBuiltIns;
      const cached = { ...vendor, cache_read_price: "0.075" };
      const builtIns = [cached, aggregator];

      expect(findBuiltIn(builtIns, row.model, row.provider)).toBe(cached);
      expect(builtInLookup(builtIns)(row)).toBe(cached);
    });

    it.each(["openrouter", "OpenRouter"])(
      "finds the vendor's built-in price on %s, which lists the price of one of its providers",
      (provider) => {
        const [vendor, aggregator] = aggregatorBuiltIns;
        const listed = {
          ...aggregator,
          model: "openrouter/openai/gpt-4o-mini",
          provider: "openrouter",
          input_price: "0.01",
        };

        expect(findBuiltIn([vendor, listed], row.model, provider)).toBe(vendor);
      },
    );

    it.each([
      ["input", { input_price: "0.33" }],
      ["output", { output_price: "0.71" }],
      ["cache read", { cache_read_price: "0.05" }],
    ])(
      "finds the aggregator's own built-in price when its %s rate differs",
      (_, rates) => {
        const [vendor, aggregator] = aggregatorBuiltIns;
        const own = { ...aggregator, ...rates };

        expect(findBuiltIn([vendor, own], row.model, row.provider)).toBe(own);
      },
    );

    it.each([
      ["input", { input_price: "0.33" }],
      ["output", { output_price: "0.71" }],
    ])(
      "finds the aggregator's own built-in price when its %s rate differs and it has no cache rate",
      (_, rates) => {
        const [vendor, aggregator] = aggregatorBuiltIns;
        const cached = { ...vendor, cache_read_price: "0.075" };
        const own = { ...aggregator, ...rates };

        expect(findBuiltIn([cached, own], row.model, row.provider)).toBe(own);
      },
    );

    it("finds the aggregator's own built-in price under a provider alias", () => {
      const [vendor, aggregator] = aggregatorBuiltIns;
      const own = {
        ...aggregator,
        model: "together_ai/openai/gpt-4o-mini",
        provider: "together_ai",
        input_price: "0.33",
      };

      expect(findBuiltIn([vendor, own], row.model, "Together")).toBe(own);
    });

    it.each(["constructor", "__proto__"])(
      "finds the vendor's built-in price for a provider named %s",
      (provider) => {
        expect(findBuiltIn(aggregatorBuiltIns, row.model, provider)).toBe(
          aggregatorBuiltIns[0],
        );
      },
    );

    it("keeps the vendor's built-in price when the aggregator's has no rate", () => {
      const [vendor, aggregator] = aggregatorBuiltIns;
      const unpriced = { ...aggregator, input_price: "0", output_price: "0" };

      expect(findBuiltIn([vendor, unpriced], row.model, row.provider)).toBe(
        vendor,
      );
    });

    it("replaces a free vendor price, but not one billed per character", () => {
      const [vendor, aggregator] = aggregatorBuiltIns;
      const free = { ...vendor, input_price: "0", output_price: "0" };
      const perCharacter = { ...free, mode: "audio_speech" };

      expect(findBuiltIn([free, aggregator], row.model, row.provider)).toBe(
        aggregator,
      );
      expect(
        findBuiltIn([perCharacter, aggregator], row.model, row.provider),
      ).toBe(perCharacter);
    });

    it("looks under the vendor only for a row with a provider", () => {
      expect(
        findBuiltIn(aggregatorBuiltIns, "openai/gpt-4o-mini", ""),
      ).toBeUndefined();
      expect(
        builtInLookup(aggregatorBuiltIns)({ ...row, provider: "" }),
      ).toBeUndefined();
    });
  });
});

describe("soleProviderOf", () => {
  const prices = [
    { model: "gpt-4o-mini", provider: "openai" },
    { model: "gemini-2.5-flash", provider: "gemini" },
    { model: "gemini-2.5-flash", provider: "vertex_ai-language-models" },
    { model: "acme-finetune-v3", provider: "vllm" },
    { model: "acme-finetune-v3", provider: "" },
  ];

  it("names the one provider that prices the model, ignoring case and spaces", () => {
    expect(soleProviderOf(prices, " GPT-4o-Mini ")).toBe("openai");
  });

  it("leaves out a price without a provider", () => {
    expect(soleProviderOf(prices, "acme-finetune-v3")).toBe("vllm");
  });

  it("names none for a model priced under several providers, or under none", () => {
    expect(soleProviderOf(prices, "gemini-2.5-flash")).toBeUndefined();
    expect(soleProviderOf(prices, "acme-unlisted")).toBeUndefined();
  });
});

describe("matchingNames", () => {
  it("lists the exact name, then names that start with it shortest first, then the rest", () => {
    expect(
      matchingNames(
        [
          "gpt-4o-transcribe-diarize",
          "azure/gpt-4",
          "gpt-4o-mini",
          "gpt-3.5-turbo",
          "gpt-4.5",
          "gpt-4o",
          "gpt-4.1",
          "GPT-4",
          "openai/gpt-4o",
        ],
        " Gpt-4 ",
      ),
    ).toEqual([
      "GPT-4",
      "gpt-4o",
      "gpt-4.1",
      "gpt-4.5",
      "gpt-4o-mini",
      "gpt-4o-transcribe-diarize",
      "azure/gpt-4",
      "openai/gpt-4o",
    ]);
  });

  it("keeps the list as it is while nothing is typed", () => {
    expect(matchingNames(["openai", "anthropic"], " ")).toEqual([
      "openai",
      "anthropic",
    ]);
  });
});

describe("appliedRateLookup", () => {
  const entry = (
    model: string,
    provider: string,
    row?: Partial<ModelPriceRow>,
  ): CatalogEntry => ({
    key: `${model}|${provider}`,
    model,
    provider,
    type: row?.kind === "alias" ? "alias" : row ? "custom" : "default",
    prices: {},
    ...(row && { row: { model, provider, kind: "fixed", ...row } }),
  });
  const SEARCHES = [{ field_key: "web_search_requests", rate: "10" }];
  const ALIAS = entry("team-llm", "", {
    kind: "alias",
    alias_of: { model: "acme-llm", provider: "" },
  });

  it("finds an alias's rate through the one provider that prices its target, when the span's provider doesn't", () => {
    const lookup = appliedRateLookup([
      ALIAS,
      entry("acme-llm", "vllm", { custom_rates: SEARCHES }),
    ]);

    expect(lookup(ALIAS, "web_search_requests")).toEqual({
      rate: "10",
      viaAlias: true,
    });
  });

  it("finds none when two providers price the target, as the backend can't pick one", () => {
    const lookup = appliedRateLookup([
      ALIAS,
      entry("acme-llm", "vllm", { custom_rates: SEARCHES }),
      entry("acme-llm", "together", { custom_rates: SEARCHES }),
    ]);

    expect(lookup(ALIAS, "web_search_requests")).toBeUndefined();
  });

  it("finds the rate of an alias's target for a model the alias prices, and none for an alias of it", () => {
    const pricedByAlias: CatalogEntry = {
      ...entry("gpt-4o-mini-2024-07-18", "openai"),
      pricedBy: { model: "gpt-4o-mini", provider: "openai" },
    };
    const aliasOfDated = entry("team-mini", "openai", {
      kind: "alias",
      alias_of: { model: "gpt-4o-mini-2024-07-18", provider: "openai" },
    });
    const lookup = appliedRateLookup([
      entry("gpt-4o-mini", "openai", {
        kind: "alias",
        alias_of: { model: "acme-llm", provider: "vllm" },
      }),
      entry("acme-llm", "vllm", { custom_rates: SEARCHES }),
      pricedByAlias,
      aliasOfDated,
    ]);

    expect(lookup(pricedByAlias, "web_search_requests")).toEqual({
      rate: "10",
      viaAlias: false,
    });
    expect(lookup(aliasOfDated, "web_search_requests")).toBeUndefined();
  });

  describe("copySourceLookup", () => {
    const priced = (
      model: string,
      provider: string,
      prices: Partial<Record<PriceField, string>>,
      row?: Partial<ModelPriceRow>,
    ): CatalogEntry => ({ ...entry(model, provider, row), prices });

    it("copies the prices and custom rates of the model on the named provider, or on the one provider pricing it", () => {
      const copyOf = copySourceLookup([
        ALIAS,
        priced(
          "acme-llm",
          "vllm",
          { input_price: "1" },
          { custom_rates: SEARCHES },
        ),
        priced("gpt-4o", "openai", { input_price: "2.5", output_price: "10" }),
        priced("gpt-4o", "azure", { input_price: "2.75" }),
      ]);

      expect(copyOf({ model: "acme-llm", provider: "" }, "")).toEqual({
        from: "acme-llm|vllm",
        prices: { input_price: "1" },
        rates: SEARCHES,
      });
      expect(copyOf({ model: "GPT-4o", provider: "OpenAI" }, "")).toEqual({
        from: "gpt-4o|openai",
        prices: { input_price: "2.5", output_price: "10" },
        rates: [],
      });
      expect(copyOf({ model: "gpt-4o", provider: "" }, "azure")).toEqual({
        from: "gpt-4o|azure",
        prices: { input_price: "2.75" },
        rates: [],
      });
    });

    it("copies an Any provider row for a target on a provider it has no price of its own on", () => {
      const copyOf = copySourceLookup([
        priced(
          "acme-llm",
          "",
          { input_price: "1" },
          { custom_rates: SEARCHES },
        ),
      ]);

      expect(copyOf({ model: "acme-llm", provider: "vllm" }, "")).toEqual({
        from: "acme-llm|",
        prices: { input_price: "1" },
        rates: SEARCHES,
      });
    });

    it("copies the built-in price of a target one of the organization's aliases prices, as the backend follows one alias", () => {
      const copyOf = copySourceLookup([
        entry("gpt-4o-mini", "openai", {
          kind: "alias",
          alias_of: { model: "acme-llm", provider: "vllm" },
        }),
        priced(
          "acme-llm",
          "vllm",
          { input_price: "1" },
          { custom_rates: SEARCHES },
        ),
        {
          ...priced("gpt-4o-mini-2024-07-18", "openai", { input_price: "1" }),
          builtIn: {
            model: "gpt-4o-mini-2024-07-18",
            provider: "openai",
            input_price: "0.15",
            output_price: "0.6",
          },
          pricedBy: { model: "gpt-4o-mini", provider: "openai" },
          pricedByType: "alias",
        },
      ]);

      expect(
        copyOf({ model: "gpt-4o-mini-2024-07-18", provider: "openai" }, ""),
      ).toEqual({
        from: "gpt-4o-mini-2024-07-18|openai",
        prices: { input_price: "0.15", output_price: "0.6" },
        rates: [],
      });
    });

    it("finds nothing for an alias, a name no provider prices alone, or no name", () => {
      const copyOf = copySourceLookup([
        ALIAS,
        priced("gpt-4o", "openai", { input_price: "2.5" }),
        priced("gpt-4o", "azure", { input_price: "2.75" }),
      ]);

      expect(copyOf({ model: "team-llm", provider: "" }, "")).toBeUndefined();
      expect(copyOf({ model: "gpt-4o", provider: "" }, "")).toBeUndefined();
      expect(copyOf({ model: " ", provider: "openai" }, "")).toBeUndefined();
    });
  });
});

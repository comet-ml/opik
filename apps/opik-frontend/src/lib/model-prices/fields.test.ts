import {
  canonicalFieldKey,
  describeBilling,
  describePerUnit,
  describeRateUnit,
  describeFieldChanges,
  describeFieldRate,
  describeRates,
  fieldByKey,
  fieldsOf,
  findField,
  isFieldInUseProblem,
  labelOfKey,
  newFieldOf,
  normalizeFieldKey,
  rebaseRates,
  replaceFields,
  rowsRating,
  toEditableField,
  unitOfKey,
  usageKeysRead,
  validateField,
  validateFieldKey,
  validateRate,
  validateNewFieldKey,
  validateRates,
} from "./fields";
import {
  describeChanges,
  describeHistoryEntry,
  describePrices,
  groupLoadedHistory,
} from "./describe";
import { changedFields, isSameRow, toEditableRow } from "./rows";
import { validateRow } from "./validation";
import type {
  ModelPriceFieldDef,
  ModelPriceHistoryEntry,
  ModelPriceList,
  ModelPriceRow,
} from "./types";

const WEB_SEARCH: ModelPriceFieldDef = {
  id: "f1",
  field_key: "web_search_requests",
  label: "Web searches",
  category: "request",
  unit: "request",
  rate_per: 1000,
  created_at: "2026-12-06T10:00:00Z",
};

const AUDIO: ModelPriceFieldDef = {
  field_key: "audio_input_tokens",
  label: "Audio input tokens",
  category: "audio",
  unit: "token",
  rate_per: 1_000_000,
  built_in: true,
};

const ROW: ModelPriceRow = {
  model: "gpt-4o",
  provider: "openai",
  kind: "fixed",
  input_price: "2.50",
  custom_rates: [
    { field_key: "web_search_requests", rate: "10.0" },
    { field_key: "audio_input_tokens", rate: "40" },
  ],
};

const list = (overrides: Partial<ModelPriceList> = {}): ModelPriceList => ({
  version: 7,
  rows: [ROW],
  fields: [WEB_SEARCH],
  built_in_fields: [AUDIO],
  custom_rates_enabled: true,
  ...overrides,
});

const noBuiltIn = () => undefined;

describe("custom rates on a row", () => {
  it("keeps a row's rates in key order with canonical numbers", () => {
    expect(toEditableRow(ROW).custom_rates).toEqual([
      { field_key: "audio_input_tokens", rate: "40" },
      { field_key: "web_search_requests", rate: "10" },
    ]);
  });

  it("sends an empty list, which clears the rates, but nothing for a row that carries none", () => {
    expect(toEditableRow({ ...ROW, custom_rates: [] }).custom_rates).toEqual(
      [],
    );
    expect(
      "custom_rates" in toEditableRow({ ...ROW, custom_rates: null }),
    ).toBe(false);
  });

  it("drops rates from an alias, which bills its target's", () => {
    const alias: ModelPriceRow = {
      ...ROW,
      kind: "alias",
      alias_of: { model: "gpt-4o", provider: "openai" },
    };
    expect(toEditableRow(alias).custom_rates).toBeUndefined();
  });

  it("treats no rates and an empty list as the same row", () => {
    const bare = { ...ROW, custom_rates: undefined };
    expect(isSameRow(bare, { ...ROW, custom_rates: [] })).toBe(true);
    expect(isSameRow(bare, ROW)).toBe(false);
    expect(
      isSameRow(ROW, {
        ...ROW,
        custom_rates: [...(ROW.custom_rates ?? [])].reverse(),
      }),
    ).toBe(true);
  });

  it("reports a changed rate as a changed field", () => {
    const next = {
      ...ROW,
      custom_rates: [{ field_key: "web_search_requests", rate: "12" }],
    };
    expect(Object.keys(changedFields(ROW, next))).toEqual(["custom_rates"]);
    expect(changedFields(ROW, { ...ROW })).toEqual({});
  });

  it("lets a row set only custom rates, billing tokens at the built-in price", () => {
    const rateOnly: ModelPriceRow = {
      model: "gpt-4o",
      provider: "openai",
      kind: "fixed",
      custom_rates: [{ field_key: "web_search_requests", rate: "10" }],
    };
    expect(validateRow(rateOnly)).toEqual([]);
    expect(validateRow({ ...rateOnly, custom_rates: [] })[0].code).toBe(
      "no_price",
    );
  });

  it("describes rates in prices and changes, by usage key", () => {
    expect(describePrices(ROW)).toBe(
      "input 2.5 · audio_input_tokens 40 · web_search_requests 10",
    );
    expect(
      describePrices({
        model: "m",
        provider: "",
        kind: "fixed",
        custom_rates: [{ field_key: "web_search_requests", rate: "10" }],
      }),
    ).toBe("built-in token prices, if any · web_search_requests 10");
    expect(
      describeChanges(
        ROW,
        {
          ...ROW,
          custom_rates: [
            { field_key: "web_search_requests", rate: "12" },
            { field_key: "video_duration_seconds", rate: "0.1" },
          ],
        },
        noBuiltIn,
      ),
    ).toEqual([
      "rate audio_input_tokens 40 → removed",
      "rate video_duration_seconds not set → 0.1",
      "rate web_search_requests 10 → 12",
    ]);
  });
});

describe("priced fields", () => {
  it("lists built-in fields first, then the organization's by name", () => {
    const zeta = { ...WEB_SEARCH, field_key: "z", label: "Zeta" };
    expect(
      fieldsOf(list({ fields: [zeta, WEB_SEARCH] })).map(
        (field) => field.field_key,
      ),
    ).toEqual(["audio_input_tokens", "web_search_requests", "z"]);
    expect(fieldsOf(undefined)).toEqual([]);
  });

  it("saves fields without ids or audit stamps and keeps every row as it is", () => {
    const request = replaceFields(list(), [
      { ...WEB_SEARCH, label: " Searches ", note: " " },
    ]);
    expect(request.expected_version).toBe(7);
    expect(request.fields).toEqual([
      {
        field_key: "web_search_requests",
        label: "Searches",
        category: "request",
        unit: "request",
        rate_per: 1000,
      },
    ]);
    expect(request.rows[0].custom_rates).toHaveLength(2);
  });

  it("never sends part_of, which the backend refuses, even when an older server listed it", () => {
    const listed = { ...WEB_SEARCH, part_of: "input" } as ModelPriceFieldDef;

    expect(replaceFields(list(), [listed]).fields?.[0]).not.toHaveProperty(
      "part_of",
    );
  });

  it("drops the original_usage prefix spans report usage under", () => {
    expect(canonicalFieldKey(" original_usage.web_search_requests ")).toBe(
      "web_search_requests",
    );
    expect(
      toEditableField({ ...WEB_SEARCH, field_key: "original_usage.x" })
        .field_key,
    ).toBe("x");
  });

  it("finds the rows that rate a field, leaving out aliases", () => {
    const alias: ModelPriceRow = {
      model: "a",
      provider: "",
      kind: "alias",
      alias_of: { model: "gpt-4o", provider: "openai" },
      custom_rates: [{ field_key: "web_search_requests", rate: "1" }],
    };
    expect(rowsRating([ROW, alias], "web_search_requests")).toEqual([ROW]);
    expect(rowsRating([ROW], "nothing")).toEqual([]);
  });

  it("refuses keys Opik already bills as tokens, in any spelling", () => {
    expect(normalizeFieldKey("gen_ai.usage.inputTokens")).toBe("input_tokens");
    expect(validateFieldKey("promptTokens", { forField: true })?.code).toBe(
      "reserved_key",
    );
    expect(
      validateFieldKey("completion_tokens_details.audio_tokens", {
        forField: true,
      })?.code,
    ).toBe("reserved_key");
    expect(
      validateFieldKey("promptTokens", { forField: false }),
    ).toBeUndefined();
    expect(validateFieldKey("web search", { forField: true })?.code).toBe(
      "invalid_field_key",
    );
    expect(
      validateFieldKey("server_tool_use.web_search_requests", {
        forField: true,
      }),
    ).toBeUndefined();
  });

  it("checks a field's name, key and what its rates are quoted per", () => {
    const codes = (field: ModelPriceFieldDef, others = [AUDIO, WEB_SEARCH]) =>
      validateField(field, others).map((problem) => problem.code);
    expect(codes({ ...WEB_SEARCH, field_key: "searches" })).toEqual([]);
    expect(codes(WEB_SEARCH)).toEqual(["duplicate_field"]);
    expect(codes({ ...AUDIO, built_in: false })).toEqual(["reserved_key"]);
    expect(
      codes({ ...WEB_SEARCH, field_key: "s", label: " ", rate_per: 1.5 }),
    ).toEqual(["missing_label", "invalid_rate_per"]);
    expect(codes({ ...WEB_SEARCH, field_key: "s", rate_per: 0 })).toEqual([
      "invalid_rate_per",
    ]);
  });

  it("describes built-in fields at Opik's price and the others on top of the tokens", () => {
    expect(describeBilling(AUDIO)).toBe(
      "Opik's built-in price unless a model sets a rate",
    );
    expect(describeBilling(WEB_SEARCH)).toBe("Added on top of the token cost");
  });

  it("recognizes every in-use refusal, including codes added later", () => {
    const of = (code: string) =>
      isFieldInUseProblem({ row: null, field: null, code, message: "" });
    expect(of("rate_field_in_use")).toBe(true);
    expect(of("field_in_use_billing")).toBe(true);
    expect(of("rated_field_changed")).toBe(true);
    expect(of("unknown_rate_field")).toBe(false);
  });

  it("checks rates like the backend", () => {
    expect(validateRate("10")).toBeUndefined();
    expect(validateRate("")?.code).toBe("missing_rate");
    expect(validateRate("abc")?.code).toBe("not_a_number");
    expect(validateRate("-1")?.code).toBe("negative_price");
    expect(validateRate("0.00000000001")?.code).toBe("too_many_decimals");
    expect(validateRate("1000001")?.code).toBe("price_too_high");
    expect(validateRate("1000000")).toBeUndefined();
  });

  it("numbers rate problems as the backend does", () => {
    const known = fieldByKey(fieldsOf(list()));
    expect(
      validateRates(
        [
          { field_key: "web_search_requests", rate: "1" },
          { field_key: "web_search_requests", rate: "x" },
          { field_key: "nope", rate: "1" },
        ],
        known,
      ).map((problem) => [problem.field, problem.code]),
    ).toEqual([
      ["custom_rates[1]", "duplicate_rate"],
      ["custom_rates[1]", "not_a_number"],
      ["custom_rates[2]", "unknown_rate_field"],
    ]);
  });

  it("refuses a rate of 0 on every field, as an empty rate is how a model doesn't charge for one", () => {
    const known = fieldByKey(fieldsOf(list()));
    expect(
      validateRates(
        [
          { field_key: "audio_input_tokens", rate: "0" },
          { field_key: "web_search_requests", rate: "0.00" },
        ],
        known,
      ).map((problem) => [problem.field, problem.message]),
    ).toEqual([
      [
        "custom_rates[0]",
        "Must be above 0. Leave it empty to use the built-in price",
      ],
      [
        "custom_rates[1]",
        "Must be above 0. Leave it empty if this model doesn't charge for it",
      ],
    ]);
  });

  it("names a price with no key and a key listed twice", () => {
    const known = fieldByKey(fieldsOf(list()));
    expect(
      validateRates(
        [
          { field_key: "", rate: "1" },
          { field_key: "web_search_requests", rate: "1" },
          { field_key: "web_search_requests", rate: "2" },
        ],
        known,
      ).map((problem) => problem.message),
    ).toEqual([
      "Every price needs a name",
      '"web_search_requests" is listed twice',
    ]);
  });

  it("describes rates with what they're quoted per", () => {
    expect(describeFieldRate("10.0", WEB_SEARCH)).toBe("$10 per 1K requests");
    expect(describeRates(ROW.custom_rates, fieldByKey([WEB_SEARCH]))).toEqual([
      "Web searches: $10 per 1K requests",
      "audio_input_tokens: 40",
    ]);
  });

  it("describes a field's changes for history", () => {
    expect(
      describeFieldChanges(WEB_SEARCH, {
        ...WEB_SEARCH,
        label: "Searches",
        rate_per: 1,
        note: "new",
      }),
    ).toEqual([
      "label Web searches → Searches",
      "quoted per 1K requests → request",
      "note changed",
    ]);
  });
});

describe("field history", () => {
  const fieldEntry = (
    entry: Partial<ModelPriceHistoryEntry>,
  ): ModelPriceHistoryEntry => ({
    list_version: 3,
    row_id: "f1",
    action: "created",
    entity: "field",
    created_at: "2026-12-06T10:00:00Z",
    created_by: "sasha",
    ...entry,
  });

  it("describes added, changed and removed fields", () => {
    expect(
      describeHistoryEntry(fieldEntry({ after_field: WEB_SEARCH }), noBuiltIn),
    ).toBe("added field Web searches (web_search_requests)");
    expect(
      describeHistoryEntry(
        fieldEntry({ action: "deleted", before_field: WEB_SEARCH }),
        noBuiltIn,
      ),
    ).toBe("removed field Web searches (web_search_requests)");
    expect(
      describeHistoryEntry(
        fieldEntry({
          action: "updated",
          before_field: WEB_SEARCH,
          after_field: { ...WEB_SEARCH, unit: "unit" },
        }),
        noBuiltIn,
      ),
    ).toBe("field Web searches (web_search_requests): unit request → unit");
  });

  it("keeps a field and a price with the same id apart", () => {
    const price: ModelPriceHistoryEntry = {
      list_version: 3,
      row_id: "f1",
      action: "created",
      after: ROW,
      created_at: "2026-12-06T10:00:00Z",
      created_by: "sasha",
    };
    const versions = groupLoadedHistory(
      [price, fieldEntry({ after_field: WEB_SEARCH }), price],
      false,
      noBuiltIn,
    );
    expect(versions[0].lines).toHaveLength(2);
  });
});

describe("rebaseRates", () => {
  const rate = (field_key: string, value: string) => ({
    field_key,
    rate: value,
  });
  const fromTheirs = (added: { field_key: string; rate: string }) => ({
    ...added,
    id: 0,
  });
  const base = [
    rate("web_search_requests", "10"),
    rate("audio_seconds", "0.01"),
  ];

  it("takes their change, removal and addition on keys I left alone", () => {
    const mine = base.map((r, i) => ({ ...r, id: i + 1 }));
    const theirs = [
      rate("web_search_requests", "12"),
      rate("video_seconds", "0.5"),
    ];

    expect(rebaseRates(base, mine, theirs, fromTheirs)).toEqual([
      { id: 1, field_key: "web_search_requests", rate: "12" },
      { id: 0, field_key: "video_seconds", rate: "0.5" },
    ]);
  });

  it("keeps my change on a key and theirs on the others", () => {
    const mine = [
      { id: 1, field_key: "web_search_requests", rate: "11" },
      { id: 2, field_key: "audio_seconds", rate: "0.010" },
    ];
    const theirs = [
      rate("web_search_requests", "12"),
      rate("audio_seconds", "0.02"),
    ];

    // 0.010 is the loaded 0.01 typed again, so the key counts as left alone.
    expect(rebaseRates(base, mine, theirs, fromTheirs)).toEqual([
      { id: 1, field_key: "web_search_requests", rate: "11" },
      { id: 2, field_key: "audio_seconds", rate: "0.02" },
    ]);
  });

  it("keeps a rate I removed removed and one I added or haven't finished", () => {
    const mine = [
      { id: 2, field_key: "audio_seconds", rate: "0.01" },
      { id: 3, field_key: "video_seconds", rate: "" },
      { id: 4, field_key: "", rate: "" },
    ];
    const theirs = [
      rate("web_search_requests", "12"),
      rate("audio_seconds", "0.01"),
    ];

    expect(rebaseRates(base, mine, theirs, fromTheirs)).toEqual(mine);
  });
});

describe("usageKeysRead", () => {
  it("names the provider keys a built-in token field is read from", () => {
    expect(
      usageKeysRead({ field_key: "reasoning_tokens", built_in: true }),
    ).toEqual([
      {
        key: "completion_tokens_details.reasoning_tokens",
        source: "OpenAI Chat Completions",
      },
      {
        key: "output_tokens_details.reasoning_tokens",
        source: "OpenAI Responses",
      },
      { key: "thoughtsTokenCount", source: "Gemini" },
    ]);
  });

  it("reads other built-in fields and own fields by their key", () => {
    expect(
      usageKeysRead({ field_key: "video_duration_seconds", built_in: true }),
    ).toEqual([{ key: "video_duration_seconds" }]);
    expect(usageKeysRead({ field_key: "reasoning_tokens" })).toEqual([
      { key: "reasoning_tokens" },
    ]);
  });
});

describe("a field typed into a model's prices", () => {
  it("reads its unit from the key's last word", () => {
    expect(unitOfKey("web_search_requests")).toBe("request");
    expect(unitOfKey("server_tool_use.web_search_requests")).toBe("request");
    expect(unitOfKey("audio_seconds")).toBe("second");
    expect(unitOfKey("videoDurationMs")).toBe("millisecond");
    expect(unitOfKey("generated_images")).toBe("image");
    expect(unitOfKey("image_count")).toBe("image");
    expect(unitOfKey("tts_input_characters")).toBe("character");
    expect(unitOfKey("tool_tokens")).toBe("token");
    expect(unitOfKey("platform_fee")).toBe("unit");
  });

  it("names it after the key's last part", () => {
    expect(labelOfKey("web_search_requests")).toBe("Web search requests");
    expect(
      labelOfKey("original_usage.server_tool_use.web_search_requests"),
    ).toBe("Web search requests");
    expect(labelOfKey("cachedAudioSeconds")).toBe("Cached audio seconds");
    expect(labelOfKey("___")).toBe("___");
  });

  it("fills what the backend needs, quoted per one unit and tokens per 1M", () => {
    expect(newFieldOf(" original_usage.web_search_requests ")).toEqual({
      field_key: "web_search_requests",
      label: "Web search requests",
      category: "request",
      unit: "request",
      rate_per: 1,
    });
    expect(newFieldOf("frames")).toMatchObject({
      category: "video",
      unit: "frame",
      rate_per: 1,
    });
    expect(newFieldOf("generated_images")).toMatchObject({
      category: "image",
      unit: "image",
    });
    expect(newFieldOf("audio_seconds")).toMatchObject({
      category: "audio",
      unit: "second",
    });
    expect(newFieldOf("tool_tokens")).toMatchObject({
      category: "other",
      unit: "token",
      rate_per: 1_000_000,
    });
    expect(newFieldOf("platform_fee")).toMatchObject({
      label: "Platform fee",
      category: "other",
      unit: "unit",
      rate_per: 1,
    });
  });

  it("finds the field a typed key means, as the backend matches it", () => {
    const fields = fieldsOf(list());
    expect(findField(fields, "Web_Search_Requests")).toBe(WEB_SEARCH);
    expect(findField(fields, "original_usage.web_search_requests")).toBe(
      WEB_SEARCH,
    );
    expect(findField(fields, "audioInputTokens")?.field_key).toBe(
      "audio_input_tokens",
    );
    expect(findField(fields, "webSearchRequests")).toBeUndefined();
    expect(findField(fields, " ")).toBeUndefined();
  });

  it("checks a new key like the backend, up to the field limit", () => {
    expect(validateNewFieldKey("web search", 0)?.code).toBe(
      "invalid_field_key",
    );
    expect(validateNewFieldKey("prompt_tokens", 0)?.code).toBe("reserved_key");
    expect(validateNewFieldKey("platform_fee", 49)).toBeUndefined();
    expect(validateNewFieldKey("platform_fee", 50)?.message).toBe(
      "Your organization has 50 fields of its own, the most allowed. Pick one of them, or remove one in Manage fields.",
    );
  });

  it("says what a rate is quoted per, and what it comes to for one unit", () => {
    expect(describeRateUnit(WEB_SEARCH)).toBe("/ 1K requests");
    expect(describeRateUnit(AUDIO)).toBe("/ 1M tokens");
    expect(describePerUnit("2", WEB_SEARCH)).toBe("= $0.002 / request");
    expect(describePerUnit("40", AUDIO)).toBe("= $0.00004 / token");
    expect(describePerUnit("0.5", { unit: "second", rate_per: 1 })).toBe(
      "= $0.5 / second",
    );
    expect(describePerUnit("3", { unit: "minute", rate_per: 60 })).toBe(
      "= $0.05 / minute",
    );
    expect(describePerUnit("", WEB_SEARCH)).toBeUndefined();
    expect(describePerUnit("abc", WEB_SEARCH)).toBeUndefined();
  });
});

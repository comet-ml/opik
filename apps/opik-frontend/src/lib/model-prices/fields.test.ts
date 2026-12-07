import {
  billingOf,
  canonicalFieldKey,
  describeBilling,
  describeFieldChanges,
  describeFieldRate,
  describeRates,
  fieldByKey,
  fieldsOf,
  isFieldInUseProblem,
  normalizeFieldKey,
  rebaseRates,
  replaceFields,
  rowsRating,
  toEditableField,
  usageKeysRead,
  validateField,
  validateFieldKey,
  validateRate,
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
  part_of: "none",
  created_at: "2026-12-06T10:00:00Z",
};

const AUDIO: ModelPriceFieldDef = {
  field_key: "audio_input_tokens",
  label: "Audio input tokens",
  category: "audio",
  unit: "token",
  rate_per: 1_000_000,
  part_of: "input",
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
        part_of: "none",
      },
    ]);
    expect(request.rows[0].custom_rates).toHaveLength(2);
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

  it("lets only a field counted in tokens be part of the input or output tokens", () => {
    const codes = (field: ModelPriceFieldDef) =>
      validateField(field, []).map((problem) => problem.code);
    expect(codes({ ...WEB_SEARCH, part_of: "input" })).toEqual([
      "part_of_needs_tokens",
    ]);
    expect(
      codes({
        ...WEB_SEARCH,
        field_key: "image_tokens",
        unit: "token",
        part_of: "input",
      }),
    ).toEqual([]);
  });

  it("describes built-in fields as Opik bills them", () => {
    const builtIn = (field_key: string, unit: ModelPriceFieldDef["unit"]) => ({
      ...AUDIO,
      field_key,
      unit,
      part_of: "none" as const,
    });
    expect(billingOf(builtIn("audio_input_tokens", "token"))).toBe("input");
    expect(billingOf(builtIn("audio_output_tokens", "token"))).toBe("output");
    expect(billingOf(builtIn("reasoning_tokens", "token"))).toBe("output");
    expect(describeBilling(builtIn("reasoning_tokens", "token"))).toBe(
      "Part of the output tokens",
    );
    expect(describeBilling(builtIn("video_duration_seconds", "second"))).toBe(
      "Opik's built-in price unless a model sets a rate",
    );
    expect(describeBilling(WEB_SEARCH)).toBe("Billed on its own");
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

  it("refuses a rate of 0 on built-in token fields only", () => {
    const known = fieldByKey(fieldsOf(list()));
    expect(
      validateRates(
        [
          { field_key: "audio_input_tokens", rate: "0" },
          { field_key: "web_search_requests", rate: "0" },
        ],
        known,
      ).map((problem) => [problem.field, problem.code]),
    ).toEqual([["custom_rates[0]", "rate_not_positive"]]);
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
        part_of: "output",
        note: "new",
      }),
    ).toEqual([
      "label Web searches → Searches",
      "quoted per 1K requests → request",
      "billed on its own → part of the output tokens",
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

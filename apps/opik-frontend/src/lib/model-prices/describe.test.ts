import type { ModelPriceHistoryEntry, ModelPriceRow } from "./types";
import {
  describeChanges,
  describeHistoryEntry,
  describeRemoval,
  describeReplaceResult,
  describeRowPrice,
  groupHistory,
  groupLoadedHistory,
  rowLabel,
  summarizeBatch,
} from "./describe";

const GPT_4O: ModelPriceRow = {
  model: "gpt-4o",
  provider: "openai",
  kind: "fixed",
  input_price: "2",
  output_price: "8.5",
};

const hasBuiltIn = () => ({
  model: "gpt-4o",
  provider: "openai",
  input_price: "2.5",
  output_price: "10",
  cache_read_price: "1.25",
  cache_write_price: "3",
});

const ALIAS: ModelPriceRow = {
  model: "bifrost/gpt-4o",
  provider: "",
  kind: "alias",
  alias_of: { model: "gpt-4o", provider: "" },
};

describe("describe", () => {
  it("labels a row by model and provider", () => {
    expect(rowLabel(GPT_4O)).toBe("gpt-4o on openai");
    expect(rowLabel(ALIAS)).toBe("bifrost/gpt-4o on any provider");
  });

  it("describes what a row charges", () => {
    expect(describeRowPrice(GPT_4O)).toBe("input 2 · output 8.5");
    expect(describeRowPrice(ALIAS)).toBe(
      "priced like gpt-4o on the span's own provider",
    );
    expect(describeRowPrice({ model: "x", kind: "fixed" })).toBe(
      "built-in prices",
    );
  });

  it("lists each changed field", () => {
    expect(
      describeChanges(
        GPT_4O,
        {
          ...GPT_4O,
          output_price: "8",
          cache_read_price: "1.25",
          note: "new",
        },
        hasBuiltIn,
      ),
    ).toEqual(["output 8.5 → 8", "cache read built-in → 1.25", "note changed"]);
    expect(
      describeChanges(GPT_4O, { ...GPT_4O, input_price: "2.00" }, hasBuiltIn),
    ).toEqual([]);
  });

  it("says a custom model's missing price is not set, not built-in", () => {
    const custom: ModelPriceRow = {
      model: "qa-chat-model",
      provider: "qa-acme",
      kind: "fixed",
      input_price: "1",
      output_price: "3",
    };
    const noBuiltIn = () => undefined;

    expect(
      describeChanges(
        custom,
        { ...custom, output_price: "4", cache_read_price: "0.1" },
        noBuiltIn,
      ),
    ).toEqual(["output 3 → 4", "cache read not set → 0.1"]);
    expect(
      describeChanges(
        { ...custom, cache_write_price: "20" },
        custom,
        noBuiltIn,
      ),
    ).toEqual(["cache write 20 → not set"]);
  });

  it("says not set for a field the built-in price doesn't have either", () => {
    const builtInGpt4o = () => ({
      model: "gpt-4o",
      provider: "openai",
      input_price: "2.5",
      output_price: "10",
      cache_read_price: "1.25",
    });

    expect(
      describeChanges(
        { ...GPT_4O, cache_read_price: "1" },
        { ...GPT_4O, cache_write_price: "20" },
        builtInGpt4o,
      ),
    ).toEqual(["cache read 1 → built-in", "cache write not set → 20"]);
  });

  it("says a free row's unset cache price is 0, not built-in", () => {
    expect(
      describeChanges(
        { ...GPT_4O, input_price: "0", cache_read_price: "0.5" },
        { ...GPT_4O, input_price: "0" },
        hasBuiltIn,
      ),
    ).toEqual(["cache read 0.5 → 0 (input is free)"]);
  });

  it("describes a switch between own prices and an alias", () => {
    expect(
      describeChanges(
        GPT_4O,
        {
          ...GPT_4O,
          kind: "alias",
          alias_of: { model: "gpt-4.1", provider: "openai" },
        },
        hasBuiltIn,
      ),
    ).toEqual(["now priced like gpt-4.1 on openai"]);
    expect(
      describeChanges(
        ALIAS,
        { ...ALIAS, kind: "fixed", input_price: "1" },
        hasBuiltIn,
      ),
    ).toEqual(["now has its own prices: input 1"]);
  });

  it("groups history entries by the version they made, newest first", () => {
    const entry = (
      version: number,
      action: ModelPriceHistoryEntry["action"],
      before: ModelPriceRow | null,
      after: ModelPriceRow | null,
    ): ModelPriceHistoryEntry => ({
      list_version: version,
      row_id: `${version}-${action}`,
      action,
      before,
      after,
      created_at: `2026-11-0${version}T10:00:00Z`,
      created_by: version === 3 ? "maria" : "daniel",
    });

    const versions = groupHistory(
      [
        entry(3, "updated", GPT_4O, { ...GPT_4O, output_price: "8" }),
        entry(3, "deleted", ALIAS, null),
        entry(2, "created", null, ALIAS),
      ],
      hasBuiltIn,
    );

    expect(versions).toEqual([
      {
        version: 3,
        createdAt: "2026-11-03T10:00:00Z",
        createdBy: "maria",
        added: 0,
        changed: 1,
        removed: 1,
        lines: [
          "gpt-4o on openai: output 8.5 → 8",
          "removed bifrost/gpt-4o on any provider",
        ],
      },
      {
        version: 2,
        createdAt: "2026-11-02T10:00:00Z",
        createdBy: "daniel",
        added: 1,
        changed: 0,
        removed: 0,
        lines: [
          "added bifrost/gpt-4o on any provider: priced like gpt-4o on the span's own provider",
        ],
      },
    ]);
  });

  it("calls removing an override restoring its defaults, and removing anything else a removal", () => {
    const deleted = (before: ModelPriceRow): ModelPriceHistoryEntry => ({
      list_version: 4,
      row_id: before.model,
      action: "deleted",
      before,
      after: null,
      created_at: "2026-11-04T10:00:00Z",
      created_by: "maria",
    });
    const noBuiltIn = () => undefined;

    expect(describeHistoryEntry(deleted(GPT_4O), hasBuiltIn)).toBe(
      "restored the defaults of gpt-4o on openai",
    );
    expect(describeHistoryEntry(deleted(GPT_4O), noBuiltIn)).toBe(
      "removed gpt-4o on openai",
    );
    expect(describeHistoryEntry(deleted(ALIAS), hasBuiltIn)).toBe(
      "removed bifrost/gpt-4o on any provider",
    );
  });

  it("says what each rate in a dry-run result is quoted per, for saved and new fields", () => {
    const searches = {
      field_key: "web_search_requests",
      label: "Web searches",
      category: "request" as const,
      unit: "request" as const,
      rate_per: 1000,
    };
    const fee = {
      field_key: "platform_fee",
      label: "Platform fee",
      category: "other" as const,
      unit: "unit" as const,
      rate_per: 1,
    };
    const rated = (
      ...custom_rates: { field_key: string; rate: string }[]
    ): ModelPriceRow => ({ ...GPT_4O, custom_rates });

    expect(
      describeReplaceResult(
        {
          version: 7,
          saved: false,
          created: [
            {
              model: "acme-search",
              provider: "",
              kind: "fixed",
              custom_rates: [
                { field_key: "web_search_requests", rate: "0.01" },
              ],
            },
          ],
          updated: [
            {
              before: rated({ field_key: "web_search_requests", rate: "10" }),
              after: rated(
                { field_key: "web_search_requests", rate: "12" },
                { field_key: "platform_fee", rate: "0.5" },
                { field_key: "unknown_key", rate: "2" },
              ),
            },
            {
              before: rated({ field_key: "web_search_requests", rate: "10" }),
              after: rated(),
            },
          ],
          deleted: [],
          unchanged: 0,
          fields_created: [fee],
          warnings: [],
        },
        hasBuiltIn,
        [searches],
      ),
    ).toMatchObject({
      created: [
        "acme-search on any provider: built-in token prices, if any · web_search_requests $0.01 per 1K requests",
      ],
      updated: [
        "gpt-4o on openai: rate platform_fee not set → $0.5 per unit, rate unknown_key not set → 2, rate web_search_requests $10 → $12 per 1K requests",
        "gpt-4o on openai: rate web_search_requests $10 per 1K requests → removed",
      ],
    });
  });

  it("describes a dry-run result", () => {
    expect(
      describeReplaceResult(
        {
          version: 7,
          saved: false,
          created: [ALIAS],
          updated: [
            { before: GPT_4O, after: { ...GPT_4O, input_price: "1.9" } },
          ],
          deleted: [{ model: "old", provider: "openai", kind: "fixed" }],
          unchanged: 4,
          warnings: [],
        },
        hasBuiltIn,
      ),
    ).toEqual({
      created: [
        "bifrost/gpt-4o on any provider: priced like gpt-4o on the span's own provider",
      ],
      updated: ["gpt-4o on openai: input 2 → 1.9"],
      deleted: ["old on openai"],
      fieldsCreated: [],
      fieldsUpdated: [],
      fieldsDeleted: [],
    });
  });
});

describe("summarizeBatch", () => {
  it("names only the counts that are not zero", () => {
    expect(summarizeBatch({ added: 2, changed: 0, unchanged: 3 })).toBe(
      "2 added, 3 unchanged",
    );
    expect(summarizeBatch({ added: 0, changed: 1, unchanged: 0 })).toBe(
      "1 changed",
    );
    expect(summarizeBatch({ added: 0, changed: 0, unchanged: 4 })).toBe(
      "4 unchanged",
    );
    expect(summarizeBatch({ added: 0, changed: 0, unchanged: 0 })).toBe(
      "Nothing changes",
    );
  });
});

describe("groupLoadedHistory", () => {
  const entry = (version: number, model: string): ModelPriceHistoryEntry => ({
    list_version: version,
    row_id: model,
    action: "created",
    after: { model, provider: "acme", kind: "fixed", input_price: "1" },
    created_at: "2026-11-01T10:00:00Z",
    created_by: "maria",
  });
  const firstPage = [entry(5, "a"), entry(4, "b")];

  it("holds back the oldest version while older pages may hold more of it", () => {
    expect(
      groupLoadedHistory(firstPage, true, () => undefined).map(
        (version) => version.version,
      ),
    ).toEqual([5]);
  });

  it("shows a version split across pages as one, once both are loaded", () => {
    const versions = groupLoadedHistory(
      [...firstPage, entry(4, "c"), entry(3, "d")],
      false,
      () => undefined,
    );

    expect(versions.map((version) => [version.version, version.added])).toEqual(
      [
        [5, 1],
        [4, 2],
        [3, 1],
      ],
    );
  });

  it("counts an entry once when a save between page loads repeats it on the next page", () => {
    const versions = groupLoadedHistory(
      [...firstPage, entry(4, "b"), entry(3, "d")],
      false,
      () => undefined,
    );

    expect(
      versions.map((version) => [
        version.version,
        version.added,
        version.lines.length,
      ]),
    ).toEqual([
      [5, 1, 1],
      [4, 1, 1],
      [3, 1, 1],
    ]);
  });
});

describe("describeRemoval", () => {
  it("says a row's custom rates go with it", () => {
    expect(describeRemoval(true, true)).toBe(
      "Spans saved after this use Opik's built-in price for this model. Its custom rates are removed too. Spans already saved keep their cost.",
    );
    expect(describeRemoval(false)).toBe(
      "Spans saved after this won't have a price for this model. Spans already saved keep their cost.",
    );
  });
});

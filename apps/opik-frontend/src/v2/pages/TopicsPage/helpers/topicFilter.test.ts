import { describe, expect, it } from "vitest";
import { Filter } from "@/types/filters";
import { LOGS_SOURCE } from "@/types/traces";
import { chipsToFilters } from "@/shared/filter-chips/lib/chipsToFilters";
import { sanitizeFilters } from "@/shared/filter-chips/lib/sanitizeFilters";
import { buildTraceChipDefinitions } from "@/v2/pages-shared/traces/traceChipDefinitions";
import { ChipDefinition } from "@/shared/filter-chips/types";
import {
  buildTopicChip,
  getTopicChipOptions,
  getTopicFilterIds,
} from "@/v2/pages-shared/traces/topicChipOptions";
import { buildTopicFilters } from "./topicFilter";

const options = { items: [], isLoading: false };

// No topic chip means Topics are off.
const definitions = (topicChip?: ChipDefinition) =>
  buildTraceChipDefinitions({
    projectId: "p1",
    traceScoreOptions: options,
    spanScoreOptions: options,
    isGuardrailsEnabled: false,
    logsSource: LOGS_SOURCE.sdk,
    topicChip,
  });

const summary = (filters: Filter[]) =>
  filters.map(({ field, operator, value }) => [field, operator, value]);

describe("buildTopicFilters", () => {
  const filters = buildTopicFilters("t1");

  // Logs queries with the chips' filters, rebuilt from the sanitized URL ones in the chips' order.
  const expectApplied = (defs: ReturnType<typeof definitions>) => {
    const { values, dropped } = sanitizeFilters(filters, defs);
    expect(dropped).toEqual([]);
    const applied = summary(chipsToFilters(defs, values));
    expect(applied).toHaveLength(filters.length);
    expect(applied).toEqual(expect.arrayContaining(summary(filters)));
  };

  // The Logs page turns its URL filters into chips and drops what no chip can hold.
  it("survives the Logs chips when Topics are on", () => {
    expectApplied(
      definitions(
        buildTopicChip(
          getTopicChipOptions(
            [{ id: "t1", name: "Garden layouts", rank: 1 }],
            getTopicFilterIds(filters),
          ),
        ),
      ),
    );
  });

  it("survives the Logs chips before the toggles and the topics load", () => {
    expectApplied(
      definitions(
        buildTopicChip(
          getTopicChipOptions(undefined, getTopicFilterIds(filters)),
        ),
      ),
    );
  });
});

import { afterEach, describe, expect, it, vi } from "vitest";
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
import { buildTopicFilters, TOPICS_LOGS_DATE_RANGE } from "./topicFilter";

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

  it("builds the same filters for the same topic, so the sample query stays cached", () => {
    expect(buildTopicFilters("t1")).toEqual(filters);
  });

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

describe("TOPICS_LOGS_DATE_RANGE", () => {
  const realTz = process.env.TZ;

  afterEach(() => {
    process.env.TZ = realTz;
    vi.useRealTimers();
    vi.resetModules();
  });

  // The read's window_from: the first of the last 30 UTC days, today included.
  const windowFrom = (now: string) => {
    const day = new Date(now);
    day.setUTCHours(0, 0, 0, 0);
    day.setUTCDate(day.getUTCDate() - 29);
    return day.toISOString().replace(".000Z", "Z");
  };

  // Logs' date presets are fixed when their module loads, so each case loads them at its own clock and time zone.
  const logsRangeAt = async (now: string, tz: string) => {
    process.env.TZ = tz;
    vi.useFakeTimers({ toFake: ["Date"] });
    vi.setSystemTime(new Date(now));
    vi.resetModules();
    const { calculateIntervalConfig } =
      await import("@/v2/pages-shared/traces/MetricDateRangeSelect/utils");
    return calculateIntervalConfig(TOPICS_LOGS_DATE_RANGE);
  };

  // A topic's count is over window_from to now, so the logs panel's total matches it only on that range.
  it.each([
    ["2026-12-01T12:00:00Z", "UTC"],
    ["2026-11-30T23:30:00Z", "Europe/Kyiv"],
    ["2026-12-01T00:30:00Z", "America/Los_Angeles"],
    ["2026-12-01T03:00:00Z", "Pacific/Kiritimati"],
  ])(
    "opens the logs panel on window_from to now at %s in %s",
    async (now, tz) => {
      const { intervalStart, intervalEnd } = await logsRangeAt(now, tz);
      expect(intervalStart).toBe(windowFrom(now));
      expect(intervalEnd).toBeUndefined();
    },
  );
});

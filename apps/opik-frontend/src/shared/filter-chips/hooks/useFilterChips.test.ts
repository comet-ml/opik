import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { act, renderHook } from "@testing-library/react";

import { ChipDefinition } from "@/shared/filter-chips/types";
import { Filter } from "@/types/filters";
import { COLUMN_TYPE } from "@/types/shared";

const setRawFilters = vi.fn();
let mockRawFilters: Filter[] | undefined;
let mockPinnedIds: string[] | undefined;
const setPinnedIds = vi.fn((update: (prev?: string[]) => string[]) => {
  mockPinnedIds = update(mockPinnedIds);
});

vi.mock("use-query-params", () => ({
  JsonParam: {},
  useQueryParam: vi.fn(() => [mockRawFilters, setRawFilters]),
}));

// Only the pinned-ids storage is faked; filter memory uses the real library.
vi.mock("use-local-storage-state", async (importOriginal) => {
  const actual =
    await importOriginal<typeof import("use-local-storage-state")>();
  return {
    default: (key: string, options?: Parameters<typeof actual.default>[1]) =>
      key.startsWith("chips:pinnedConfig:")
        ? [mockPinnedIds, setPinnedIds]
        : actual.default(key, options),
  };
});

import useFilterChips, {
  getSeenDefaultPinnedChipsStorageKey,
} from "./useFilterChips";

const booleanDef: ChipDefinition = {
  id: "with_errors",
  field: "error_info",
  label: "With errors",
  kind: "boolean",
  onOperator: "is_not_empty",
  columnType: COLUMN_TYPE.errors,
};

const singleSelectDef: ChipDefinition = {
  id: "type",
  field: "type",
  label: "Type",
  kind: "single-select",
  options: [
    { label: "LLM", value: "llm" },
    { label: "Tool", value: "tool" },
  ],
  columnType: COLUMN_TYPE.category,
  operator: "=",
};

const numericDef: ChipDefinition = {
  id: "duration",
  field: "duration",
  label: "Duration",
  kind: "numeric",
  columnType: COLUMN_TYPE.duration,
};

const DEFINITIONS: ChipDefinition[] = [booleanDef, singleSelectDef, numericDef];

const setup = (overrides?: {
  raw?: Filter[];
  pinned?: string[];
  definitions?: ChipDefinition[];
  defaultPinned?: string[];
  onChange?: () => void;
  persistKey?: string;
}) => {
  mockRawFilters = overrides?.raw;
  mockPinnedIds = overrides?.pinned;
  return renderHook(() =>
    useFilterChips({
      tableId: "test",
      urlKey: "test_filters",
      definitions: overrides?.definitions ?? DEFINITIONS,
      defaultPinned: overrides?.defaultPinned ?? [],
      onChange: overrides?.onChange,
      persistKey: overrides?.persistKey,
    }),
  );
};

const PERSIST_KEY = "test-memory";

const remember = (filters: Filter[]) =>
  localStorage.setItem(PERSIST_KEY, JSON.stringify(filters));

const readRemembered = () => {
  const raw = localStorage.getItem(PERSIST_KEY);
  return raw ? JSON.parse(raw) : undefined;
};

const f = (overrides: Partial<Filter>): Filter => ({
  id: overrides.id ?? "f",
  field: overrides.field ?? "",
  type: overrides.type ?? "",
  operator: overrides.operator ?? "=",
  key: overrides.key,
  value: overrides.value ?? "",
});

describe("useFilterChips", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mockRawFilters = undefined;
    mockPinnedIds = undefined;
    localStorage.clear();
  });

  describe("initial state with empty URL", () => {
    it("chipsPinned reflects defaultPinned when localStorage is empty", () => {
      const { result } = setup({ defaultPinned: ["with_errors"] });
      expect(result.current.chipsPinned.map((d) => d.id)).toEqual([
        "with_errors",
      ]);
    });

    it("chipsUnpinned is the complement of pinnedIds within definitions", () => {
      const { result } = setup({ defaultPinned: ["with_errors"] });
      expect(result.current.chipsUnpinned.map((d) => d.id)).toEqual([
        "type",
        "duration",
      ]);
    });

    it("values and filters are empty", () => {
      const { result } = setup();
      expect(result.current.values).toEqual({});
      expect(result.current.filters).toEqual([]);
    });
  });

  describe("URL deep-link populates values via sanitizeFilters", () => {
    it("a valid URL filter becomes a chip value", () => {
      const { result } = setup({
        raw: [
          f({
            field: "type",
            operator: "=",
            value: "llm",
            type: COLUMN_TYPE.category,
          }),
        ],
      });
      expect(result.current.values).toEqual({ type: { value: "llm" } });
    });

    it("filters output mirrors the chip value", () => {
      const { result } = setup({
        raw: [
          f({
            field: "type",
            operator: "=",
            value: "llm",
            type: COLUMN_TYPE.category,
          }),
        ],
      });
      expect(result.current.filters).toHaveLength(1);
      expect(result.current.filters[0]).toMatchObject({
        field: "type",
        operator: "=",
        value: "llm",
      });
    });
  });

  describe("chipsPinned = pinnedIds ∪ appliedIds", () => {
    it("an applied chip shows up in chipsPinned even when not in pinnedIds", () => {
      const { result } = setup({
        raw: [
          f({
            field: "type",
            operator: "=",
            value: "llm",
            type: COLUMN_TYPE.category,
          }),
        ],
        pinned: ["with_errors"],
      });
      const pinned = result.current.chipsPinned.map((d) => d.id);
      expect(pinned).toContain("with_errors");
      expect(pinned).toContain("type");
    });

    it("chipsUnpinned excludes both pinned and applied", () => {
      const { result } = setup({
        raw: [
          f({
            field: "type",
            operator: "=",
            value: "llm",
            type: COLUMN_TYPE.category,
          }),
        ],
        pinned: ["with_errors"],
      });
      const unpinned = result.current.chipsUnpinned.map((d) => d.id);
      expect(unpinned).not.toContain("with_errors");
      expect(unpinned).not.toContain("type");
      expect(unpinned).toContain("duration");
    });

    it("when nothing is applied, chipsPinned matches pinnedIds exactly", () => {
      const { result } = setup({ pinned: ["with_errors", "type"] });
      expect(result.current.chipsPinned.map((d) => d.id)).toEqual([
        "with_errors",
        "type",
      ]);
    });

    it("preserves pin order regardless of definition order", () => {
      const { result } = setup({ pinned: ["duration", "with_errors"] });
      expect(result.current.chipsPinned.map((d) => d.id)).toEqual([
        "duration",
        "with_errors",
      ]);
    });

    it("appends applied-but-not-pinned chips after explicit pins", () => {
      const { result } = setup({
        raw: [
          f({
            field: "type",
            operator: "=",
            value: "llm",
            type: COLUMN_TYPE.category,
          }),
        ],
        pinned: ["with_errors"],
      });
      expect(result.current.chipsPinned.map((d) => d.id)).toEqual([
        "with_errors",
        "type",
      ]);
    });
  });

  describe("applyValue", () => {
    it("writes the new filter to the URL", () => {
      const { result } = setup();
      act(() => result.current.applyValue("type", { value: "llm" }));
      expect(setRawFilters).toHaveBeenCalledOnce();
      const updater = setRawFilters.mock.calls[0][0];
      const next = updater(undefined);
      expect(next).toHaveLength(1);
      expect(next[0]).toMatchObject({
        field: "type",
        operator: "=",
        value: "llm",
      });
    });

    it("auto-pins the chip via localStorage", () => {
      const { result } = setup();
      act(() => result.current.applyValue("type", { value: "llm" }));
      expect(setPinnedIds).toHaveBeenCalledOnce();
      const updater = setPinnedIds.mock.calls[0][0];
      expect(updater([])).toEqual(["type"]);
    });

    it("is idempotent on the pinned list when the chip is already pinned", () => {
      const { result } = setup({ pinned: ["type"] });
      act(() => result.current.applyValue("type", { value: "tool" }));
      const updater = setPinnedIds.mock.calls[0][0];
      expect(updater(["type"])).toEqual(["type"]);
    });
  });

  describe("clearValue", () => {
    it("removes the chip's filter from the URL", () => {
      const raw = [
        f({
          field: "type",
          operator: "=",
          value: "llm",
          type: COLUMN_TYPE.category,
        }),
      ];
      const { result } = setup({ raw });
      act(() => result.current.clearValue("type"));
      const updater = setRawFilters.mock.calls[0][0];
      expect(updater(raw)).toBeUndefined();
    });

    it("does not touch pinnedIds", () => {
      const raw = [
        f({
          field: "type",
          operator: "=",
          value: "llm",
          type: COLUMN_TYPE.category,
        }),
      ];
      const { result } = setup({ raw });
      act(() => result.current.clearValue("type"));
      expect(setPinnedIds).not.toHaveBeenCalled();
    });
  });

  describe("clearAll", () => {
    it("writes undefined to the URL", () => {
      const raw = [
        f({
          field: "type",
          operator: "=",
          value: "llm",
          type: COLUMN_TYPE.category,
        }),
      ];
      const { result } = setup({ raw });
      act(() => result.current.clearAll());
      const updater = setRawFilters.mock.calls[0][0];
      expect(updater(raw)).toBeUndefined();
    });

    it("does not touch pinnedIds", () => {
      const { result } = setup();
      act(() => result.current.clearAll());
      expect(setPinnedIds).not.toHaveBeenCalled();
    });
  });

  describe("pinChip", () => {
    it("adds the id to pinnedIds", () => {
      const { result } = setup();
      act(() => result.current.pinChip("type"));
      expect(setPinnedIds).toHaveBeenCalledOnce();
      const updater = setPinnedIds.mock.calls[0][0];
      expect(updater([])).toEqual(["type"]);
    });

    it("is idempotent when the chip is already pinned", () => {
      const { result } = setup();
      act(() => result.current.pinChip("type"));
      const updater = setPinnedIds.mock.calls[0][0];
      expect(updater(["type"])).toEqual(["type"]);
    });

    it("does not touch the URL", () => {
      const { result } = setup();
      act(() => result.current.pinChip("type"));
      expect(setRawFilters).not.toHaveBeenCalled();
    });
  });

  describe("defaults added after the pins were saved", () => {
    const SEEN_KEY = getSeenDefaultPinnedChipsStorageKey("test");

    const seen = (ids: string[]) =>
      localStorage.setItem(SEEN_KEY, JSON.stringify(ids));

    const readSeen = () => JSON.parse(localStorage.getItem(SEEN_KEY) ?? "null");

    it("records the defaults as seen and keeps them when nothing is saved", () => {
      const { result } = setup({ defaultPinned: ["with_errors", "type"] });
      expect(result.current.chipsPinned.map((d) => d.id)).toEqual([
        "with_errors",
        "type",
      ]);
      expect(setPinnedIds).not.toHaveBeenCalled();
      expect(readSeen()).toEqual(["with_errors", "type"]);
    });

    it("pins a new default once after the saved pins", () => {
      seen(["with_errors"]);
      const { result } = setup({
        pinned: ["duration", "with_errors"],
        defaultPinned: ["with_errors", "type"],
      });
      expect(result.current.chipsPinned.map((d) => d.id)).toEqual([
        "duration",
        "with_errors",
        "type",
      ]);
      expect(setPinnedIds).toHaveBeenCalledOnce();
      const updater = setPinnedIds.mock.calls[0][0];
      expect(updater(["duration", "with_errors"])).toEqual([
        "duration",
        "with_errors",
        "type",
      ]);
      expect(readSeen()).toEqual(["with_errors", "type"]);
    });

    it("keeps a seen default unpinned", () => {
      seen(["with_errors", "type"]);
      const { result } = setup({
        pinned: ["with_errors"],
        defaultPinned: ["with_errors", "type"],
      });
      expect(result.current.chipsPinned.map((d) => d.id)).toEqual([
        "with_errors",
      ]);
      expect(setPinnedIds).not.toHaveBeenCalled();
    });

    it("keeps defaults seen earlier in the seen list", () => {
      seen(["duration"]);
      setup({
        pinned: ["with_errors", "type"],
        defaultPinned: ["with_errors", "type"],
      });
      expect(setPinnedIds).not.toHaveBeenCalled();
      expect(readSeen()).toEqual(["duration", "with_errors", "type"]);
    });

    it("replaces a malformed seen list", () => {
      localStorage.setItem(SEEN_KEY, JSON.stringify("type"));
      setup({
        pinned: ["with_errors", "type"],
        defaultPinned: ["with_errors", "type"],
      });
      expect(readSeen()).toEqual(["with_errors", "type"]);
    });

    it("pins every missing default once for pins saved before seen defaults were recorded", () => {
      const { result } = setup({
        pinned: ["duration"],
        defaultPinned: ["with_errors", "type"],
      });
      expect(result.current.chipsPinned.map((d) => d.id)).toEqual([
        "duration",
        "with_errors",
        "type",
      ]);
      const updater = setPinnedIds.mock.calls[0][0];
      expect(updater(["duration"])).toEqual([
        "duration",
        "with_errors",
        "type",
      ]);
      expect(readSeen()).toEqual(["with_errors", "type"]);
    });
  });

  describe("malformed saved pins", () => {
    it("falls back to the default pins and replaces the saved value", () => {
      const { result } = setup({
        pinned: { type: true } as unknown as string[],
        defaultPinned: ["with_errors"],
      });
      expect(result.current.chipsPinned.map((d) => d.id)).toEqual([
        "with_errors",
      ]);
      act(() => result.current.pinChip("type"));
      expect(mockPinnedIds).toEqual(["with_errors", "type"]);
    });
  });

  describe("unpinChip", () => {
    it("removes the id from pinnedIds", () => {
      const { result } = setup();
      act(() => result.current.unpinChip("type"));
      expect(setPinnedIds).toHaveBeenCalledOnce();
      const updater = setPinnedIds.mock.calls[0][0];
      expect(updater(["type", "with_errors"])).toEqual(["with_errors"]);
    });

    it("also clears the chip's URL value", () => {
      const raw = [
        f({
          field: "type",
          operator: "=",
          value: "llm",
          type: COLUMN_TYPE.category,
        }),
      ];
      const { result } = setup({ raw });
      act(() => result.current.unpinChip("type"));
      expect(setRawFilters).toHaveBeenCalledOnce();
      const updater = setRawFilters.mock.calls[0][0];
      expect(updater(raw)).toBeUndefined();
    });
  });

  describe("onChange firing", () => {
    it("does not fire on initial mount with empty URL", () => {
      const onChange = vi.fn();
      setup({ onChange });
      expect(onChange).not.toHaveBeenCalled();
    });

    it("does not fire on initial mount when URL already has filters", () => {
      const onChange = vi.fn();
      setup({
        raw: [
          f({
            field: "type",
            operator: "=",
            value: "llm",
            type: COLUMN_TYPE.category,
          }),
        ],
        onChange,
      });
      expect(onChange).not.toHaveBeenCalled();
    });

    it("fires when filters content changes between renders", () => {
      const onChange = vi.fn();
      const { rerender } = setup({ onChange });
      mockRawFilters = [
        f({
          field: "type",
          operator: "=",
          value: "llm",
          type: COLUMN_TYPE.category,
        }),
      ];
      rerender();
      expect(onChange).toHaveBeenCalled();
    });
  });

  describe("persistence", () => {
    const llm = f({
      field: "type",
      operator: "=",
      value: "llm",
      type: COLUMN_TYPE.category,
    });
    const tool = f({
      field: "type",
      operator: "=",
      value: "tool",
      type: COLUMN_TYPE.category,
    });

    describe("restore", () => {
      it("returns the restored filters on the first render", () => {
        remember([llm]);
        const renders: Array<Record<string, unknown>> = [];
        renderHook(() => {
          const hook = useFilterChips({
            tableId: "test",
            urlKey: "test_filters",
            definitions: DEFINITIONS,
            defaultPinned: [],
            persistKey: PERSIST_KEY,
          });
          renders.push({ values: hook.values, filters: hook.filters });
          return hook;
        });
        expect(renders[0]).toMatchObject({
          values: { type: { value: "llm" } },
          filters: [expect.objectContaining({ field: "type", value: "llm" })],
        });
      });

      it("writes the restored filters to the URL when the param is absent", () => {
        remember([llm]);
        setup({ persistKey: PERSIST_KEY });
        expect(setRawFilters).toHaveBeenCalledOnce();
        expect(setRawFilters).toHaveBeenCalledWith([
          expect.objectContaining({
            field: "type",
            operator: "=",
            value: "llm",
          }),
        ]);
      });

      it("does not restore when the URL has filters", () => {
        remember([llm]);
        const { result } = setup({ raw: [tool], persistKey: PERSIST_KEY });
        expect(setRawFilters).not.toHaveBeenCalled();
        expect(result.current.values).toEqual({ type: { value: "tool" } });
      });

      it("does not restore when the URL param is an explicit empty list", () => {
        remember([llm]);
        const { result } = setup({ raw: [], persistKey: PERSIST_KEY });
        expect(setRawFilters).not.toHaveBeenCalled();
        expect(result.current.values).toEqual({});
      });

      it("does not restore when nothing is saved", () => {
        setup({ persistKey: PERSIST_KEY });
        expect(setRawFilters).not.toHaveBeenCalled();
      });

      it("does not restore an empty saved list", () => {
        remember([]);
        setup({ persistKey: PERSIST_KEY });
        expect(setRawFilters).not.toHaveBeenCalled();
      });

      it("does not restore without a persistKey", () => {
        remember([llm]);
        const { result } = setup();
        expect(setRawFilters).not.toHaveBeenCalled();
        expect(result.current.values).toEqual({});
      });

      it("restores again when the param disappears without a remount", () => {
        remember([llm]);
        const { rerender } = setup({ raw: [tool], persistKey: PERSIST_KEY });
        expect(setRawFilters).not.toHaveBeenCalled();

        mockRawFilters = undefined;
        rerender();
        expect(setRawFilters).toHaveBeenCalledWith([
          expect.objectContaining({
            field: "type",
            operator: "=",
            value: "llm",
          }),
        ]);
      });

      it("never saves on its own", () => {
        remember([llm]);
        setup({ persistKey: PERSIST_KEY });
        expect(readRemembered()).toEqual([llm]);
      });

      describe("malformed or obsolete saved data", () => {
        const unknownField = f({
          field: "no_such_field",
          operator: "=",
          value: "x",
          type: COLUMN_TYPE.string,
        });

        it("restores only the valid filters, in render and in the URL", () => {
          localStorage.setItem(
            PERSIST_KEY,
            JSON.stringify([{}, true, unknownField, llm]),
          );
          const renders: Array<Record<string, unknown>> = [];
          renderHook(() => {
            const hook = useFilterChips({
              tableId: "test",
              urlKey: "test_filters",
              definitions: DEFINITIONS,
              defaultPinned: [],
              persistKey: PERSIST_KEY,
            });
            renders.push({ values: hook.values, filters: hook.filters });
            return hook;
          });

          expect(renders[0]).toMatchObject({
            values: { type: { value: "llm" } },
            filters: [expect.objectContaining({ field: "type", value: "llm" })],
          });
          expect(setRawFilters).toHaveBeenCalledOnce();
          const written = setRawFilters.mock.calls[0][0];
          expect(written).toHaveLength(1);
          expect(written[0]).toMatchObject({ field: "type", value: "llm" });
        });

        it("restores nothing but keeps the entry when nothing survives", () => {
          const saved = [{}, true, unknownField];
          localStorage.setItem(PERSIST_KEY, JSON.stringify(saved));
          const { result } = setup({ persistKey: PERSIST_KEY });

          expect(result.current.values).toEqual({});
          expect(setRawFilters).not.toHaveBeenCalled();
          expect(readRemembered()).toEqual(saved);
        });

        it("removes a saved value that is not an array", () => {
          localStorage.setItem(PERSIST_KEY, JSON.stringify({ a: 1 }));
          const { result } = setup({ persistKey: PERSIST_KEY });

          expect(result.current.values).toEqual({});
          expect(setRawFilters).not.toHaveBeenCalled();
          expect(readRemembered()).toBeUndefined();
        });

        it("leaves storage alone when the URL already has filters", () => {
          localStorage.setItem(PERSIST_KEY, JSON.stringify([{}]));
          setup({ raw: [tool], persistKey: PERSIST_KEY });

          expect(readRemembered()).toEqual([{}]);
        });
      });
    });

    describe("save", () => {
      it("saves the next filters on applyValue", () => {
        const { result } = setup({ persistKey: PERSIST_KEY });
        act(() => result.current.applyValue("type", { value: "llm" }));
        const next = setRawFilters.mock.calls[0][0](undefined);
        expect(next).toHaveLength(1);
        expect(readRemembered()).toEqual(next);
      });

      it("builds on remembered filters when edited before the restore reaches the URL", () => {
        remember([llm]);
        const { result } = setup({ persistKey: PERSIST_KEY });
        act(() =>
          result.current.applyValue("duration", { mode: "atLeast", min: 5 }),
        );
        const next = setRawFilters.mock.lastCall![0](undefined);
        expect(next).toHaveLength(2);
        expect(next).toEqual(
          expect.arrayContaining([
            expect.objectContaining({ field: "type", value: "llm" }),
            expect.objectContaining({ field: "duration" }),
          ]),
        );
        expect(readRemembered()).toEqual(next);
      });

      it("clearAll clears remembered filters even before they reach the URL", () => {
        remember([llm]);
        const { result } = setup({ persistKey: PERSIST_KEY });
        act(() => result.current.clearAll());
        const next = setRawFilters.mock.lastCall![0](undefined);
        expect(next).toBeUndefined();
        expect(readRemembered()).toBeUndefined();
      });

      it("forgets on clearValue of the last chip", () => {
        remember([llm]);
        const { result } = setup({ raw: [llm], persistKey: PERSIST_KEY });
        act(() => result.current.clearValue("type"));
        setRawFilters.mock.calls[0][0]([llm]);
        expect(readRemembered()).toBeUndefined();
      });

      it("forgets on clearAll", () => {
        remember([llm]);
        const { result } = setup({ raw: [llm], persistKey: PERSIST_KEY });
        act(() => result.current.clearAll());
        setRawFilters.mock.calls[0][0]([llm]);
        expect(readRemembered()).toBeUndefined();
      });

      it("forgets on unpinChip of the last chip", () => {
        remember([llm]);
        const { result } = setup({ raw: [llm], persistKey: PERSIST_KEY });
        act(() => result.current.unpinChip("type"));
        setRawFilters.mock.calls[0][0]([llm]);
        expect(readRemembered()).toBeUndefined();
      });

      it("keeps remaining chips when one of several is cleared", () => {
        const errors = f({
          field: "error_info",
          operator: "is_not_empty",
          type: COLUMN_TYPE.errors,
        });
        const { result } = setup({
          raw: [llm, errors],
          persistKey: PERSIST_KEY,
        });
        act(() => result.current.clearValue("type"));
        const next = setRawFilters.mock.calls[0][0]([llm, errors]);
        expect(next).toHaveLength(1);
        expect(next[0]).toMatchObject({ field: "error_info" });
        expect(readRemembered()).toEqual(next);
      });

      it("does not save on pinChip", () => {
        const { result } = setup({ persistKey: PERSIST_KEY });
        act(() => result.current.pinChip("type"));
        expect(readRemembered()).toBeUndefined();
      });
    });

    it("behaves as before when persistKey is not passed", () => {
      const { result } = setup();
      act(() => result.current.applyValue("type", { value: "llm" }));
      expect(setRawFilters).toHaveBeenCalledOnce();
      expect(setRawFilters.mock.calls[0][0](undefined)).toHaveLength(1);
      expect(readRemembered()).toBeUndefined();
      expect(localStorage.length).toBe(0);
    });
  });

  describe("console.info on sanitize drops", () => {
    let infoSpy: ReturnType<typeof vi.spyOn>;

    beforeEach(() => {
      infoSpy = vi.spyOn(console, "info").mockImplementation(() => {});
    });

    afterEach(() => {
      infoSpy.mockRestore();
    });

    it("logs when sanitizer drops items", () => {
      setup({
        raw: [
          f({
            field: "unknown_field",
            operator: "=",
            value: "x",
            type: COLUMN_TYPE.string,
          }),
        ],
      });
      expect(infoSpy).toHaveBeenCalled();
    });

    it("does not log when nothing is dropped", () => {
      setup({
        raw: [
          f({
            field: "type",
            operator: "=",
            value: "llm",
            type: COLUMN_TYPE.category,
          }),
        ],
      });
      expect(infoSpy).not.toHaveBeenCalled();
    });
  });
});

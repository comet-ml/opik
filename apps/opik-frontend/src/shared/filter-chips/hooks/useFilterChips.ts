import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import compact from "lodash/compact";
import difference from "lodash/difference";
import isArray from "lodash/isArray";
import isEqual from "lodash/isEqual";
import keyBy from "lodash/keyBy";
import omit from "lodash/omit";
import uniq from "lodash/uniq";
import without from "lodash/without";
import useLocalStorageState from "use-local-storage-state";
import { JsonParam, useQueryParam } from "use-query-params";
import { Filter } from "@/types/filters";
import { chipsToFilters } from "@/shared/filter-chips/lib/chipsToFilters";
import { sanitizeFilters } from "@/shared/filter-chips/lib/sanitizeFilters";
import useFilterChipsAnalytics, {
  FilterRemovedSource,
} from "@/shared/filter-chips/hooks/useFilterChipsAnalytics";
import {
  ChipDefinition,
  ChipValue,
  ChipValueMap,
} from "@/shared/filter-chips/types";

export type { FilterRemovedSource };

type WriteValuesAnalytics =
  | { kind: "apply"; id: string; value: ChipValue }
  | { kind: "remove"; id: string; source: FilterRemovedSource }
  | { kind: "clear_all" };

interface UseFilterChipsArgs {
  tableId: string;
  urlKey: string;
  definitions: ChipDefinition[];
  defaultPinned: string[];
  onChange?: () => void;
  persistKey?: string;
}

interface UseFilterChipsResult {
  chipsPinned: ChipDefinition[];
  chipsUnpinned: ChipDefinition[];
  values: ChipValueMap;
  filters: Filter[];
  applyValue: (id: string, value: ChipValue) => void;
  clearValue: (id: string, source?: FilterRemovedSource) => void;
  clearAll: () => void;
  pinChip: (id: string) => void;
  unpinChip: (id: string) => void;
  managerOpen: boolean;
  setManagerOpen: (open: boolean) => void;
  openChipId: string | null;
  setOpenChipId: (id: string | null) => void;
}

export const getPinnedChipsStorageKey = (tableId: string) =>
  `chips:pinnedConfig:${tableId}`;

export const getSeenDefaultPinnedChipsStorageKey = (tableId: string) =>
  `chips:seenDefaultPinned:${tableId}`;

// A saved value that is not an array reads as the defaults and is replaced on the next change.
export const usePinnedChipIds = (tableId: string, defaultPinned: string[]) => {
  const [saved, setSaved] = useLocalStorageState<string[]>(
    getPinnedChipsStorageKey(tableId),
    { defaultValue: defaultPinned },
  );
  const pinnedIds = useMemo(
    () => (isArray(saved) ? saved : defaultPinned),
    [saved, defaultPinned],
  );
  const setPinnedIds = useCallback(
    (update: (prev: string[]) => string[]) =>
      setSaved((prev) => update(isArray(prev) ? prev : defaultPinned)),
    [setSaved, defaultPinned],
  );
  return [pinnedIds, setPinnedIds] as const;
};

const EMPTY_VALUES: ChipValueMap = {};
const EMPTY_FILTERS: Filter[] = [];
const NON_PERSISTING_STORAGE_KEY = "filter-chips:unused-persist-key";

const useFilterChips = ({
  tableId,
  urlKey,
  definitions,
  defaultPinned,
  onChange,
  persistKey,
}: UseFilterChipsArgs): UseFilterChipsResult => {
  const [storedPinnedIds, setPinnedIds] = usePinnedChipIds(
    tableId,
    defaultPinned,
  );
  const [seenDefaultPinned, setSeenDefaultPinned] = useLocalStorageState<
    string[]
  >(getSeenDefaultPinnedChipsStorageKey(tableId));
  const seenDefaults = useMemo(
    () => (isArray(seenDefaultPinned) ? seenDefaultPinned : []),
    [seenDefaultPinned],
  );

  // A saved pin list replaces the defaults, so a default added after it was saved
  // is pinned once. Lists saved before the seen defaults were recorded get every
  // missing default once; a default unpinned after that stays unpinned.
  const newDefaultPinned = useMemo(
    () => difference(defaultPinned, seenDefaults, storedPinnedIds),
    [storedPinnedIds, seenDefaults, defaultPinned],
  );

  const pinnedIds = useMemo(
    () => [...storedPinnedIds, ...newDefaultPinned],
    [storedPinnedIds, newDefaultPinned],
  );

  useEffect(() => {
    if (newDefaultPinned.length > 0) {
      setPinnedIds((prev) => uniq([...prev, ...newDefaultPinned]));
    }
    // A union, so a default that drops out for a while (a permission still
    // loading) is not treated as new when it comes back.
    const unseen = difference(defaultPinned, seenDefaults);
    if (unseen.length > 0) {
      setSeenDefaultPinned(uniq([...seenDefaults, ...unseen]));
    }
  }, [
    newDefaultPinned,
    seenDefaults,
    defaultPinned,
    setPinnedIds,
    setSeenDefaultPinned,
  ]);

  const [rawFilters, setRawFilters] = useQueryParam<Filter[] | undefined>(
    urlKey,
    JsonParam,
    { updateType: "replaceIn" },
  );

  // Hooks can't be conditional, so non-persisting callers read a key that is never written.
  const [saved, setSaved, { removeItem: removeSaved }] =
    useLocalStorageState<unknown>(persistKey ?? NON_PERSISTING_STORAGE_KEY, {
      storageSync: false,
    });
  // Saved data may be malformed or obsolete, so only what still sanitizes is restored.
  const savedFilters = useMemo(() => {
    if (!persistKey || !Array.isArray(saved)) return undefined;
    const { values: savedValues } = sanitizeFilters(
      saved as Filter[],
      definitions,
    );
    const sanitized = chipsToFilters(definitions, savedValues);
    return sanitized.length > 0 ? sanitized : undefined;
  }, [persistKey, saved, definitions]);

  // Computed during render so the first render is already filtered.
  const restored = rawFilters === undefined ? savedFilters : undefined;
  const sourceFilters = rawFilters ?? restored;

  // Only drop values of the wrong shape: an array that fails sanitizing may just
  // be missing a definition right now, so it is kept until the next edit.
  useEffect(() => {
    if (persistKey && saved !== undefined && !Array.isArray(saved)) {
      removeSaved();
    }
  }, [persistKey, saved, removeSaved]);

  // Re-runs on every URL change: re-clicking the current page's link doesn't remount it.
  useEffect(() => {
    if (restored) setRawFilters(restored);
  }, [restored, setRawFilters]);

  const urlFilters: Filter[] = useMemo(
    () => (Array.isArray(sourceFilters) ? sourceFilters : EMPTY_FILTERS),
    [sourceFilters],
  );

  const { values, dropped } = useMemo(
    () => sanitizeFilters(urlFilters, definitions),
    [urlFilters, definitions],
  );

  useEffect(() => {
    if (dropped.length === 0) return;
    console.info(
      `[FilterChips] Sanitized ${urlFilters.length} filters from "${urlKey}": ${
        Object.keys(values).length
      } applied, ${dropped.length} dropped.`,
      { dropped },
    );
  }, [dropped, urlFilters.length, urlKey, values]);

  const [managerOpen, setManagerOpenState] = useState(false);
  const [openChipId, setOpenChipId] = useState<string | null>(null);

  const analytics = useFilterChipsAnalytics({
    tableId,
    definitions,
    values,
    pinnedIds,
  });

  const chipsPinned = useMemo<ChipDefinition[]>(() => {
    const defById = keyBy(definitions, "id");
    const orderedIds = uniq([...pinnedIds, ...Object.keys(values)]);
    return compact(orderedIds.map((id) => defById[id]));
  }, [pinnedIds, values, definitions]);

  const chipsUnpinned = useMemo<ChipDefinition[]>(() => {
    const explicit = new Set(pinnedIds);
    const applied = new Set(Object.keys(values));
    return definitions.filter((d) => !explicit.has(d.id) && !applied.has(d.id));
  }, [pinnedIds, values, definitions]);

  const filters = useMemo(
    () => chipsToFilters(definitions, values),
    [definitions, values],
  );

  const writeValues = useCallback(
    (
      updater: (prev: ChipValueMap) => ChipValueMap,
      track?: WriteValuesAnalytics,
    ) => {
      setRawFilters((prevRaw) => {
        // An edit before the restore effect has run must build on the remembered filters.
        const prevFilters = Array.isArray(prevRaw)
          ? prevRaw
          : (savedFilters ?? EMPTY_FILTERS);
        const prevValues = sanitizeFilters(prevFilters, definitions).values;
        const nextValues = updater(prevValues);

        switch (track?.kind) {
          case "apply":
            if (!isEqual(prevValues[track.id], track.value)) {
              analytics.trackApplied(track.id, track.value);
            }
            break;
          case "remove":
            if (track.id in prevValues) {
              analytics.trackRemoved(track.id, track.source);
            }
            break;
          case "clear_all":
            for (const id of Object.keys(prevValues)) {
              analytics.trackRemoved(id, "clear_all");
            }
            break;
        }

        const nextFilters = chipsToFilters(definitions, nextValues);
        const next = nextFilters.length > 0 ? nextFilters : undefined;
        if (persistKey) {
          if (next) setSaved(next);
          else removeSaved();
        }
        return next;
      });
    },
    [
      definitions,
      setRawFilters,
      analytics,
      persistKey,
      savedFilters,
      setSaved,
      removeSaved,
    ],
  );

  const previousFiltersRef = useRef(filters);
  useEffect(() => {
    if (!isEqual(previousFiltersRef.current, filters)) {
      previousFiltersRef.current = filters;
      onChange?.();
    }
  }, [filters, onChange]);

  const applyValue = useCallback(
    (id: string, value: ChipValue) => {
      writeValues(
        (prev) => (isEqual(prev[id], value) ? prev : { ...prev, [id]: value }),
        { kind: "apply", id, value },
      );
      setPinnedIds((prev) => (prev.includes(id) ? prev : [...prev, id]));
    },
    [writeValues, setPinnedIds],
  );

  const clearValue = useCallback(
    (id: string, source: FilterRemovedSource = "dialog") => {
      writeValues((prev) => (id in prev ? omit(prev, id) : prev), {
        kind: "remove",
        id,
        source,
      });
    },
    [writeValues],
  );

  const clearAll = useCallback(() => {
    writeValues(() => EMPTY_VALUES, { kind: "clear_all" });
  }, [writeValues]);

  const pinChip = useCallback(
    (id: string) => {
      analytics.trackPinned(id);
      setPinnedIds((prev) => (prev.includes(id) ? prev : [...prev, id]));
    },
    [setPinnedIds, analytics],
  );

  const unpinChip = useCallback(
    (id: string) => {
      analytics.trackUnpinned(id);
      setPinnedIds((prev) => without(prev, id));
      writeValues((prev) => (id in prev ? omit(prev, id) : prev), {
        kind: "remove",
        id,
        source: "unpin",
      });
    },
    [setPinnedIds, writeValues, analytics],
  );

  const setManagerOpen = useCallback(
    (open: boolean) => {
      analytics.trackManagerOpenChange(open);
      setManagerOpenState(open);
    },
    [analytics],
  );

  return {
    chipsPinned,
    chipsUnpinned,
    values,
    filters,
    applyValue,
    clearValue,
    clearAll,
    pinChip,
    unpinChip,
    managerOpen,
    setManagerOpen,
    openChipId,
    setOpenChipId,
  };
};

export default useFilterChips;

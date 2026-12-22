import isPlainObject from "lodash/isPlainObject";

// Logged inputs and outputs are JSON, so this only guards against pathological nesting.
const MAX_DEPTH = 100;

/**
 * Counts the keys whose value is null in an object, at any depth: the keys
 * omitNullValues removes. Nulls inside arrays don't count, since omitNullValues
 * keeps them so array indices stay as logged.
 */
export const countNullValues = (value: unknown, depth = 0): number => {
  if (depth > MAX_DEPTH) return 0;

  if (Array.isArray(value)) {
    return value.reduce<number>(
      (count, item) => count + countNullValues(item, depth + 1),
      0,
    );
  }

  if (isPlainObject(value)) {
    return Object.values(value as Record<string, unknown>).reduce<number>(
      (count, item) =>
        count + (item === null ? 1 : countNullValues(item, depth + 1)),
      0,
    );
  }

  return 0;
};

/**
 * Removes the keys whose value is null from an object, at any depth. Array
 * items are cleaned but never removed. Parts with no null keys are returned
 * as they are, so the result is the same object when there is nothing to hide.
 */
export const omitNullValues = <T>(value: T, depth = 0): T => {
  if (depth > MAX_DEPTH) return value;

  if (Array.isArray(value)) {
    let changed = false;
    const items = value.map((item) => {
      const cleaned = omitNullValues(item, depth + 1);
      if (cleaned !== item) changed = true;
      return cleaned;
    });
    return (changed ? items : value) as T;
  }

  if (isPlainObject(value)) {
    let changed = false;
    const result: Record<string, unknown> = {};
    Object.entries(value as Record<string, unknown>).forEach(([key, item]) => {
      if (item === null) {
        changed = true;
        return;
      }
      const cleaned = omitNullValues(item, depth + 1);
      if (cleaned !== item) changed = true;
      result[key] = cleaned;
    });
    return (changed ? result : value) as T;
  }

  return value;
};

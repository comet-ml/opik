import isPlainObject from "lodash/isPlainObject";

// Logged inputs and outputs are JSON, so this only guards against pathological nesting.
const MAX_DEPTH = 100;

/**
 * Whether an object, at any depth, has a key whose value is null. Nulls inside
 * arrays don't count: omitNullValues keeps them, so array indices stay as logged.
 */
export const hasNullValues = (value: unknown, depth = 0): boolean => {
  if (depth > MAX_DEPTH) return false;

  if (Array.isArray(value)) {
    return value.some((item) => hasNullValues(item, depth + 1));
  }

  if (isPlainObject(value)) {
    return Object.values(value as Record<string, unknown>).some(
      (item) => item === null || hasNullValues(item, depth + 1),
    );
  }

  return false;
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

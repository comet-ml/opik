const isPlainObject = (value: unknown): value is Record<string, unknown> => {
  if (typeof value !== "object" || value === null) {
    return false;
  }
  const prototype = Object.getPrototypeOf(value);
  return prototype === Object.prototype || prototype === null;
};

/**
 * Copies arrays and plain objects at every depth, keeping every other value
 * (dates, class instances, buffers, ...) as the same reference, like the Python
 * SDK's `recursive_shallow_copy`. A container already on the current copy path
 * is kept as is, so cyclic values do not recurse forever.
 */
export const recursiveShallowCopy = <T>(
  value: T,
  onPath: Set<object> = new Set(),
): T => {
  if (!Array.isArray(value) && !isPlainObject(value)) {
    return value;
  }
  if (onPath.has(value)) {
    return value;
  }

  onPath.add(value);
  try {
    if (Array.isArray(value)) {
      return value.map((item) => recursiveShallowCopy(item, onPath)) as T;
    }
    // fromEntries defines each key as data, so an own "__proto__" key is kept
    // rather than setting the copy's prototype
    return Object.fromEntries(
      Object.entries(value).map(([key, item]) => [
        key,
        recursiveShallowCopy(item, onPath),
      ]),
    ) as T;
  } finally {
    onPath.delete(value);
  }
};

type LoggedFields = { input?: unknown; output?: unknown; metadata?: unknown };

/**
 * Copies the input, output and metadata of a trace or span when it is queued.
 * Queued entries are sent after a delay, so without the copy a caller that
 * keeps changing the same object (e.g. appending to a messages array) would
 * have its later values sent instead of the ones it logged.
 */
export const copyLoggedFields = <T extends LoggedFields>(entity: T): T => {
  const copy = { ...entity };
  for (const field of ["input", "output", "metadata"] as const) {
    if (copy[field] !== undefined) {
      copy[field] = recursiveShallowCopy(copy[field]);
    }
  }
  return copy;
};

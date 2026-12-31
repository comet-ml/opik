type Container = unknown[] | Record<string, unknown>;

const isContainer = (value: unknown): value is Container => {
  if (typeof value !== "object" || value === null) {
    return false;
  }
  if (Array.isArray(value)) {
    return true;
  }
  const prototype = Object.getPrototypeOf(value);
  return prototype === Object.prototype || prototype === null;
};

const holdsContainer = (container: Container): boolean => {
  if (Array.isArray(container)) {
    // An index loop, as a callback would box every number of a vector
    for (let index = 0; index < container.length; index++) {
      if (isContainer(container[index])) {
        return true;
      }
    }
    return false;
  }
  for (const key in container) {
    if (isContainer(container[key])) {
      return true;
    }
  }
  return false;
};

// Both forms copy the primitives natively, and the spread defines an own
// "__proto__" key as data rather than setting the copy's prototype.
const copyOneLevel = (container: Container): Container =>
  Array.isArray(container) ? container.slice() : { ...container };

/**
 * Copies arrays and plain objects at every depth, keeping every other value
 * (dates, class instances, buffers, ...) as the same reference, like the Python
 * SDK's `recursive_shallow_copy`.
 *
 * It runs on every log call, so it walks a work list rather than recursing,
 * which would overflow the stack on deeply nested values, and it only tracks
 * containers that hold other containers. Tracking them means a container that
 * is referenced more than once, or that contains itself, is copied once.
 */
export const recursiveShallowCopy = <T>(value: T): T => {
  if (!isContainer(value)) {
    return value;
  }

  const copies = new Map<Container, Container>();
  const pending: Container[] = [];

  const copyOf = (source: Container): Container => {
    if (!holdsContainer(source)) {
      return copyOneLevel(source);
    }
    let copy = copies.get(source);
    if (!copy) {
      copy = copyOneLevel(source);
      copies.set(source, copy);
      pending.push(copy);
    }
    return copy;
  };

  const root = copyOf(value);
  for (let copy = pending.pop(); copy; copy = pending.pop()) {
    if (Array.isArray(copy)) {
      for (let index = 0; index < copy.length; index++) {
        const item = copy[index];
        if (isContainer(item)) {
          copy[index] = copyOf(item);
        }
      }
    } else {
      for (const key of Object.keys(copy)) {
        const item = copy[key];
        if (isContainer(item)) {
          copy[key] = copyOf(item);
        }
      }
    }
  }

  return root as T;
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
    if (copy[field] === undefined) {
      continue;
    }
    try {
      copy[field] = recursiveShallowCopy(copy[field]);
    } catch {
      // Reading the value threw (a getter or a proxy). Keep the caller's object:
      // a log call must not throw into the code it traces.
    }
  }
  return copy;
};

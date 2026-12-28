import { logger } from "@/utils/logger";

/**
 * Per-object payload-size enforcement for spans and traces (parity with the
 * Python SDK, OPIK-7335).
 *
 * A span or trace whose `input`/`output` fields are very large - e.g. an entire
 * retrieval result set logged inline - inflates into a multi-GB structure on the
 * backend and can destabilise ingestion. This enforces a per-object size limit
 * with a simple, predictable two-pass rule:
 *   1. truncate any field that on its own exceeds the limit (common case: one
 *      giant field; small siblings kept);
 *   2. if input+output together are still over the limit, truncate the remaining
 *      truncatable field too.
 *
 * `metadata` is deliberately never truncated (it holds small structured fields
 * consumers rely on) and is excluded from the whole-object measurement, so a large
 * metadata can't trigger truncation of input/output. The one exception is a
 * metadata that can't be serialized at all (BigInt, circular reference, ...): it is
 * replaced with the marker too, as it would make the whole batch request fail.
 * The oversized field is
 * replaced with a compact marker; a warning is logged. Non-mutating: returns a
 * shallow copy with the markers applied.
 */

// Only input/output are truncatable; metadata is exempt (see the note above).
const TRUNCATABLE_FIELDS = ["input", "output"] as const;
type TruncatableField = (typeof TRUNCATABLE_FIELDS)[number];
type ReplacedField = TruncatableField | "metadata";

// Minimal shape the truncation works on - satisfied by SavedSpan / SavedTrace (create)
// and their update payloads. Constraining to this (rather than Record<string, unknown>)
// keeps interface types like SavedSpan/SavedTrace assignable.
type PayloadLike = { input?: unknown; output?: unknown; metadata?: unknown };

// What kind of object is being truncated - used only for the log message.
type PayloadKind = "span" | "trace";

const BYTES_PER_MB = 1024 * 1024;

interface TruncationMarker {
  // snake_case: this is wire data stored on the object, matching the backend / Python SDK marker.
  opik_truncated: true;
  reason: string;
}

const truncationMarker = (sizeMb: number): TruncationMarker => ({
  opik_truncated: true,
  // A non-finite size means the value couldn't be serialized to measure it (see fieldSizeMb);
  // report that rather than a bogus "InfinityMB" (Math.round(Infinity) === Infinity).
  reason: Number.isFinite(sizeMb)
    ? `<omitted_due_to_size_${Math.round(sizeMb)}MB_error_code_413_400>`
    : `<omitted_unserializable_error_code_413_400>`,
});

// Serialized size of a value in MB - what it would weigh on the wire (0 if it serializes to
// nothing). ANY serialization failure - a RangeError (a string over V8's ~512 MiB cap) or a
// TypeError (circular reference, BigInt, throwing toJSON, ...) - returns Infinity, so the field is
// always truncated regardless of the configured cap. A value we can't serialize here can't be sent
// either, so degrading it to a marker keeps span/trace creation from throwing downstream; a finite
// sentinel would let a larger cap slip an unsendable payload through to the wire.
const fieldSizeMb = (value: unknown): number => {
  try {
    const json = JSON.stringify(value);
    return json ? Buffer.byteLength(json, "utf8") / BYTES_PER_MB : 0;
  } catch {
    return Infinity;
  }
};

// Metadata is never truncated for size, but one that can't be serialized can't be sent: the whole
// batch request it is part of would throw, losing every other span/trace in it.
const unserializableMetadataOverride = (
  payload: PayloadLike,
): Partial<Record<ReplacedField, TruncationMarker>> =>
  payload.metadata != null && !Number.isFinite(fieldSizeMb(payload.metadata))
    ? { metadata: truncationMarker(Infinity) }
    : {};

/**
 * Return a shallow copy of `payload` with oversized fields replaced by a truncation
 * marker (or `payload` unchanged), plus the list of fields that were truncated.
 */
export const truncatePayloadFields = <T extends PayloadLike>(
  payload: T,
  maxSizeMb: number,
): { result: T; truncated: ReplacedField[] } => {
  const overrides = unserializableMetadataOverride(payload);

  const sizes = {} as Record<TruncatableField, number>;
  for (const field of TRUNCATABLE_FIELDS) {
    if (payload[field] != null) {
      sizes[field] = fieldSizeMb(payload[field]);
    }
  }

  // Pass 1 - fields individually over the limit (the common "one giant field").
  for (const field of TRUNCATABLE_FIELDS) {
    if (sizes[field] !== undefined && sizes[field] > maxSizeMb) {
      overrides[field] = truncationMarker(sizes[field]);
    }
  }

  // Pass 2 - hard per-object cap: if the still-inline input+output are over as a whole, truncate
  // the remaining truncatable field too. Reuse the pass-1 `sizes` instead of re-serializing the
  // whole object here - that JSON.stringify runs on the hot send path (on top of pass 1's and the
  // API client's), so at high throughput with large payloads it needlessly blocks the event loop.
  // A field already truncated in pass 1 is a tiny marker, so it contributes ~0; metadata and other
  // non-truncatable fields are excluded by construction (only input/output are summed).
  const inlineTotalMb = TRUNCATABLE_FIELDS.reduce(
    (sum, field) => sum + (overrides[field] ? 0 : (sizes[field] ?? 0)),
    0,
  );
  if (inlineTotalMb > maxSizeMb) {
    for (const field of TRUNCATABLE_FIELDS) {
      if (sizes[field] !== undefined && overrides[field] === undefined) {
        overrides[field] = truncationMarker(sizes[field]);
      }
    }
  }

  const truncated = Object.keys(overrides) as ReplacedField[];
  if (truncated.length === 0) {
    return { result: payload, truncated: [] };
  }
  return { result: { ...payload, ...overrides } as T, truncated };
};

/**
 * Truncate a span/trace payload (create or update) if its fields exceed the
 * per-object limit, logging a warning. Returns a shallow copy (or the input
 * unchanged). A `maxSizeMb <= 0` disables the size check, but a metadata that
 * can't be serialized is still replaced. `kind`/`id` are used only for the log
 * message.
 */
export const truncatePayloadIfNeeded = <T extends PayloadLike>(
  payload: T,
  maxSizeMb: number,
  kind: PayloadKind = "span",
  id?: string,
): T => {
  const label = kind.charAt(0).toUpperCase() + kind.slice(1);
  const warnUnserializableMetadata = () =>
    logger.warn(
      `${label} '${id ?? "unknown"}' metadata can't be serialized to JSON ` +
        `(e.g. a BigInt or a circular reference) and was replaced with a marker.`,
    );

  if (!maxSizeMb || maxSizeMb <= 0) {
    const overrides = unserializableMetadataOverride(payload);
    if (!overrides.metadata) {
      return payload;
    }
    warnUnserializableMetadata();
    return { ...payload, ...overrides };
  }
  const { result, truncated } = truncatePayloadFields(payload, maxSizeMb);
  if (truncated.includes("metadata")) {
    warnUnserializableMetadata();
  }
  const truncatedForSize = truncated.filter((field) => field !== "metadata");
  if (truncatedForSize.length > 0) {
    logger.warn(
      `${label} '${id ?? "unknown"}' exceeded the payload size limit of ${maxSizeMb} MB; ` +
        `truncated field(s): ${truncatedForSize.join(", ")}. ` +
        `Log large payloads as attachments to avoid truncation.`,
    );
  }
  return result;
};

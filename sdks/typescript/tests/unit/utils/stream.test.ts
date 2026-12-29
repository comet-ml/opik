import { describe, it, expect } from "vitest";
import { parseNdjsonStreamToArray } from "@/utils/stream";

// A minimal serializer matching the Schema shape used by parseNdjsonStreamToArray.
const passthroughSerializer = {
  parse: (value: unknown) => ({ ok: true as const, value }),
  // eslint-disable-next-line @typescript-eslint/no-explicit-any
} as any;

const encode = (s: string) => new TextEncoder().encode(s);

describe("parseNdjsonStreamToArray", () => {
  it("parses a complete NDJSON stream", async () => {
    const stream = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(encode('{"id":"a"}\n{"id":"b"}\n'));
        controller.close();
      },
    });
    const result = await parseNdjsonStreamToArray(stream, passthroughSerializer);
    expect(result).toEqual([{ id: "a" }, { id: "b" }]);
  });

  it("propagates a mid-stream read error instead of swallowing it and returning a partial result", async () => {
    // Regression: a connection reset mid-response must not look like a complete,
    // shorter result (which made getItems()/evaluate() silently use a subset).
    const stream = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(encode('{"id":"a"}\n'));
        controller.error(new Error("terminated"));
      },
    });
    await expect(
      parseNdjsonStreamToArray(stream, passthroughSerializer)
    ).rejects.toThrow("terminated");
  });
});

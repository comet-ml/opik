import { describe, expect, it } from "vitest";
import {
  copyLoggedFields,
  recursiveShallowCopy,
} from "@/utils/recursiveShallowCopy";

describe("recursiveShallowCopy", () => {
  it("copies nested arrays and plain objects", () => {
    const messages = [{ role: "user", content: "Hello" }];
    const value = { messages, settings: { temperature: 0 } };

    const copy = recursiveShallowCopy(value);
    messages.push({ role: "assistant", content: "Hi" });
    messages[0].content = "changed";
    value.settings.temperature = 1;

    expect(copy).toEqual({
      messages: [{ role: "user", content: "Hello" }],
      settings: { temperature: 0 },
    });
  });

  it("keeps values that are not arrays or plain objects as they are", () => {
    class Model {
      name = "model";
    }
    const date = new Date(0);
    const model = new Model();
    const bytes = Buffer.from("abc");

    const copy = recursiveShallowCopy({ date, model, bytes, text: "x", n: 1 });

    expect(copy.date).toBe(date);
    expect(copy.model).toBe(model);
    expect(copy.bytes).toBe(bytes);
    expect(copy).toMatchObject({ text: "x", n: 1 });
  });

  it("copies a value that contains itself once", () => {
    const value: Record<string, unknown> = { name: "root" };
    value.self = value;

    const copy = recursiveShallowCopy(value);

    expect(copy).not.toBe(value);
    expect(copy.name).toBe("root");
    expect(copy.self).toBe(copy);
  });

  it("copies deeply nested values without exhausting the stack", () => {
    const depth = 100_000;
    const value = JSON.parse("[".repeat(depth) + '"leaf"' + "]".repeat(depth));

    let copied = recursiveShallowCopy<unknown>(value);
    let original: unknown = value;
    let levels = 0;
    while (Array.isArray(copied) && Array.isArray(original)) {
      if (copied === original) {
        throw new Error(`level ${levels} was not copied`);
      }
      copied = copied[0];
      original = original[0];
      levels++;
    }

    expect(levels).toBe(depth);
    expect(copied).toBe("leaf");
  });

  it("copies nested shared references once each", () => {
    // 2^40 paths lead to the leaf, through 41 arrays and objects
    let value: unknown = { leaf: true };
    for (let level = 0; level < 40; level++) {
      value = [value, value];
    }

    const copy = recursiveShallowCopy(value) as unknown[];

    // compared here, not in toBe(), which walks every path to describe a mismatch
    expect(copy === value).toBe(false);
    expect(copy[0] === copy[1]).toBe(true);
  });

  it("keeps an own __proto__ key as data", () => {
    const value = JSON.parse(
      '{"__proto__": {"role": "admin", "scopes": ["all"]}, "name": "x"}',
    );

    const copy = recursiveShallowCopy(value);

    expect(Object.keys(copy)).toEqual(["__proto__", "name"]);
    expect(Object.getPrototypeOf(copy)).toBe(Object.prototype);
    expect(JSON.stringify(copy)).toBe(JSON.stringify(value));
  });

  it("copies a value that appears twice without being cyclic", () => {
    const shared = { id: 1 };
    const copy = recursiveShallowCopy({ first: shared, second: shared });

    shared.id = 2;

    expect(copy).toEqual({ first: { id: 1 }, second: { id: 1 } });
  });
});

describe("copyLoggedFields", () => {
  it("copies input, output and metadata and leaves other fields alone", () => {
    const startTime = new Date(0);
    const entity = {
      id: "span-1",
      startTime,
      input: { messages: ["hi"] },
      output: { answer: ["hello"] },
      metadata: { step: { index: 1 } },
    };

    const copy = copyLoggedFields(entity);

    expect(copy).toEqual(entity);
    expect(copy.input).not.toBe(entity.input);
    expect(copy.output).not.toBe(entity.output);
    expect(copy.metadata.step).not.toBe(entity.metadata.step);
    expect(copy.startTime).toBe(startTime);
  });

  it("keeps a value that cannot be read instead of throwing", () => {
    const input = {
      get question(): string {
        throw new Error("not available");
      },
    };
    const output = { answer: ["hello"] };

    const copy = copyLoggedFields({ id: "span-1", input, output });

    expect(copy.input).toBe(input);
    expect(copy.output).toEqual(output);
    expect(copy.output).not.toBe(output);
  });

  it("does not add fields the entity does not have", () => {
    const copy = copyLoggedFields({ id: "trace-1", input: { question: "q" } });

    expect(Object.keys(copy).sort()).toEqual(["id", "input"]);
  });
});

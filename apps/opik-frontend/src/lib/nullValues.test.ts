import { describe, it, expect } from "vitest";
import { countNullValues, omitNullValues } from "./nullValues";

describe("countNullValues", () => {
  it("counts the null keys at any depth", () => {
    expect(countNullValues({ a: null })).toBe(1);
    expect(countNullValues({ a: { b: { c: null } }, d: null })).toBe(2);
    expect(countNullValues({ a: [{ b: null }, { c: null }] })).toBe(2);
    expect(countNullValues([{ a: null }])).toBe(1);
  });

  it("ignores nulls inside arrays and other falsy values", () => {
    expect(countNullValues({ a: [null, 1] })).toBe(0);
    expect(countNullValues({ a: 0, b: "", c: false, d: [], e: {} })).toBe(0);
    expect(countNullValues({})).toBe(0);
    expect(countNullValues(null)).toBe(0);
    expect(countNullValues("text")).toBe(0);
  });
});

describe("omitNullValues", () => {
  it("removes null keys at any depth", () => {
    // Shape of a Google GenAI generate_content input
    const input = {
      model: "gemini-2.5-flash",
      contents: "Hi",
      config: {
        temperature: 0.2,
        top_p: null,
        top_k: null,
        safety_settings: null,
        thinking_config: { include_thoughts: null, thinking_budget: 0 },
      },
    };

    expect(omitNullValues(input)).toEqual({
      model: "gemini-2.5-flash",
      contents: "Hi",
      config: { temperature: 0.2, thinking_config: { thinking_budget: 0 } },
    });
  });

  it("cleans objects inside arrays but keeps the array items", () => {
    expect(
      omitNullValues({ messages: [{ role: "user", name: null }, null, 1] }),
    ).toEqual({ messages: [{ role: "user" }, null, 1] });
  });

  it("keeps falsy values that are not null", () => {
    const data = { a: 0, b: "", c: false, d: [], e: {}, f: undefined };
    expect(omitNullValues(data)).toBe(data);
  });

  it("keeps an object that only had null keys as an empty object", () => {
    expect(omitNullValues({ config: { a: null } })).toEqual({ config: {} });
  });

  it("returns the same references where nothing was removed", () => {
    const unchanged = { x: 1 };
    const data = { unchanged, list: [unchanged], changed: { y: null } };
    const result = omitNullValues(data);

    expect(result).not.toBe(data);
    expect(result.unchanged).toBe(unchanged);
    expect(result.list).toBe(data.list);
    expect(omitNullValues(unchanged)).toBe(unchanged);
  });

  it("does not mutate its input", () => {
    const data = { a: null, b: { c: null } };
    omitNullValues(data);
    expect(data).toEqual({ a: null, b: { c: null } });
  });
});

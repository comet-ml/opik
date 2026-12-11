import { describe, expect, it } from "vitest";
import { Contains } from "opik";
import { validateRequiredArguments } from "@/evaluation/metrics/argumentsValidator";

describe("validateRequiredArguments", () => {
  const metric = new Contains();

  it("passes when every required argument is present", () => {
    expect(() =>
      validateRequiredArguments(metric, { output: "abc", substring: "b" })
    ).not.toThrow();
  });

  it("names an argument that is absent", () => {
    expect(() => validateRequiredArguments(metric, { output: "abc" })).toThrow(
      "missing required arguments: substring. Available arguments: output."
    );
  });

  it("names an argument that is present but undefined", () => {
    expect(() =>
      validateRequiredArguments(metric, { output: "abc", substring: undefined })
    ).toThrow(/missing required arguments: substring\./);
  });

  it("names an argument whose value has the wrong type", () => {
    expect(() =>
      validateRequiredArguments(metric, { output: 5, substring: "b" })
    ).toThrow(/invalid argument values: output\./);
  });
});

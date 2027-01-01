import { describe, expect, it } from "vitest";
import { formatAsDuration } from "./optimization-formatters";

describe("formatAsDuration", () => {
  it.each([
    [0, "0ms"],
    [0.25, "250ms"],
    [1, "1s"],
    [12.34, "12.3s"],
    [60, "1m"],
    [89.4, "1m 29s"],
    [3725, "62m 5s"],
  ])("should format %s seconds as %s", (seconds, expected) => {
    expect(formatAsDuration(seconds)).toBe(expected);
  });

  it.each([
    [119.4, "1m 59s"],
    [119.5, "2m"],
    [119.7, "2m"],
    [3599.6, "60m"],
  ])("should carry rounded seconds into minutes: %s", (seconds, expected) => {
    expect(formatAsDuration(seconds)).toBe(expected);
  });

  it.each([
    [0.9994, "999ms"],
    [0.9996, "1s"],
    [59.94, "59.9s"],
    [59.96, "1m"],
  ])(
    "should move up a unit when rounding reaches it: %s",
    (seconds, expected) => {
      expect(formatAsDuration(seconds)).toBe(expected);
    },
  );
});

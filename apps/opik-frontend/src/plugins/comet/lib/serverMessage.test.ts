import { describe, expect, it } from "vitest";
import { getServerMessage } from "./serverMessage";

const errorWith = (data: unknown) => ({ response: { data } });

describe("getServerMessage", () => {
  it("reads the message from either field the backend uses", () => {
    expect(
      getServerMessage(errorWith({ message: "from message" }), "fallback"),
    ).toBe("from message");
    expect(getServerMessage(errorWith({ msg: "from msg" }), "fallback")).toBe(
      "from msg",
    );
    expect(
      getServerMessage(errorWith({ message: "", msg: "from msg" }), "fallback"),
    ).toBe("from msg");
  });

  it.each([
    ["no response", new Error("Network Error")],
    ["null error", null],
    ["undefined error", undefined],
    ["empty body", errorWith(undefined)],
    ["null message", errorWith({ message: null })],
    ["non-string message", errorWith({ message: { code: 400 } })],
    ["empty message", errorWith({ msg: "" })],
  ])("falls back on %s", (_, error) => {
    expect(getServerMessage(error, "fallback")).toBe("fallback");
  });
});

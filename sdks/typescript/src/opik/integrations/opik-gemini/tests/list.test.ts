import { afterEach, describe, expect, it, vi } from "vitest";
import { GoogleGenAI } from "@google/genai";
import { trackGemini } from "../src";

describe("trackGemini list()", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it.each([
    ["without arguments", undefined],
    ["with a page size", { config: { pageSize: 10 } }],
  ])("returns the SDK's Pager untraced %s", async (_, params) => {
    const names = ["models/gemini-2.5-flash", "models/gemini-2.5-pro"];
    vi.stubGlobal(
      "fetch",
      async () =>
        new Response(
          JSON.stringify({ models: names.map((name) => ({ name })) }),
          { headers: { "content-type": "application/json" } },
        ),
    );
    const client = { trace: vi.fn(), flush: vi.fn() };
    const ai = trackGemini(new GoogleGenAI({ apiKey: "test" }), {
      client: client as never,
    });

    const pager = await ai.models.list(params);

    expect(pager.page.map((model) => model.name)).toEqual(names);
    expect(pager.hasNextPage()).toBe(false);
    expect(client.trace).not.toHaveBeenCalled();
  });
});

import { describe, expect, it, vi } from "vitest";
import type { Opik } from "opik";
import { trackGemini } from "../src";

const failingGemini = () => ({
  models: {
    generateContent: async (params: unknown) => {
      void params;
      throw new Error("boom");
    },
  },
});

const generate = (tracked: ReturnType<typeof failingGemini>) =>
  tracked.models.generateContent({ model: "gemini-2.5-flash", contents: "hi" });

describe("trackGemini failed call", () => {
  it("leaves the caller's parent open", async () => {
    const parent = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
    const client = { flush: vi.fn(), trace: vi.fn() } as unknown as Opik;
    const tracked = trackGemini(failingGemini(), {
      parent: parent as never,
      client,
    });

    await expect(generate(tracked)).rejects.toThrow("boom");

    expect(parent.end).not.toHaveBeenCalled();
    expect(parent.update).not.toHaveBeenCalled();
  });
});

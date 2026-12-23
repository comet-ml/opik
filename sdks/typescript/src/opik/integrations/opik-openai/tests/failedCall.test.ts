import type { Opik } from "opik";
import { trackOpenAI } from "../src";

const failingOpenAI = () => ({
  chat: {
    completions: {
      create: async (params: unknown) => {
        void params;
        throw new Error("boom");
      },
    },
  },
});

const createChat = (tracked: ReturnType<typeof failingOpenAI>) =>
  tracked.chat.completions.create({
    model: "gpt-4o",
    messages: [{ role: "user", content: "hi" }],
  });

describe("trackOpenAI failed call", () => {
  it("leaves the caller's parent open", async () => {
    const parent = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
    const client = { flush: vi.fn(), trace: vi.fn() } as unknown as Opik;
    const tracked = trackOpenAI(failingOpenAI(), {
      parent: parent as never,
      client,
    });

    await expect(createChat(tracked)).rejects.toThrow("boom");

    expect(parent.end).not.toHaveBeenCalled();
    expect(parent.update).not.toHaveBeenCalled();
  });
});

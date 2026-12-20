/* eslint-disable @typescript-eslint/no-explicit-any */
import { describe, expect, it, vi } from "vitest";
import { trackGemini } from "../src";

type FakeCall = (...args: unknown[]) => unknown;

const failures: Record<string, (error: Error) => FakeCall> = {
  "a rejected promise": (error) => async () => {
    throw error;
  },
  "a synchronous throw": (error) => () => {
    throw error;
  },
  "a failing stream": (error) => async () =>
    (async function* () {
      yield { candidates: [{ content: { parts: [{ text: "partial" }] } }] };
      throw error;
    })(),
};

const setup = (generateContent: FakeCall, withParent: boolean) => {
  const trace = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
  const parent = { span: vi.fn(), update: vi.fn(), end: vi.fn() };
  const client = {
    trace: vi.fn(() => trace),
    flush: async () => {},
  };
  const tracked = trackGemini(
    { models: { generateContent } },
    withParent
      ? { parent: parent as any, client: client as any }
      : { client: client as any },
  );

  return { tracked, client, parent, root: withParent ? parent : trace };
};

const callAndExpectFailure = async (
  tracked: ReturnType<typeof setup>["tracked"],
  error: Error,
) => {
  await expect(
    (async () => {
      const result: any = await tracked.models.generateContent({
        model: "gemini-test",
        contents: "test",
      });
      if (result && Symbol.asyncIterator in result) {
        for await (const chunk of result as AsyncIterable<unknown>) {
          void chunk;
        }
      }
    })(),
  ).rejects.toBe(error);
};

describe.each(Object.entries(failures))(
  "trackGemini with %s",
  (_name, fail) => {
    it("records the error on a user-provided parent without ending it", async () => {
      const error = new Error(`boom_${crypto.randomUUID()}`);
      const { tracked, client, parent } = setup(fail(error), true);

      await callAndExpectFailure(tracked, error);

      expect(client.trace).not.toHaveBeenCalled();
      expect(parent.span).toHaveBeenCalledTimes(1);
      expect(parent.span.mock.calls[0][0].errorInfo.message).toBe(
        error.message,
      );
      expect(parent.end).not.toHaveBeenCalled();
    });

    it("ends the trace it created when there is no user-provided parent", async () => {
      const error = new Error(`boom_${crypto.randomUUID()}`);
      const { tracked, root } = setup(fail(error), false);

      await callAndExpectFailure(tracked, error);

      expect(root.span).toHaveBeenCalledTimes(1);
      expect(root.span.mock.calls[0][0].errorInfo.message).toBe(error.message);
      expect(root.end).toHaveBeenCalledTimes(1);
    });
  },
);

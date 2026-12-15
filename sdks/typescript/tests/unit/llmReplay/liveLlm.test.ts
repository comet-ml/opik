import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { TestContext } from "vitest";
import { LIVE_KEY } from "../../integration/llmReplay/cassettes";
import { liveLlm } from "../../integration/llmReplay/liveLlm";
import {
  startLlmProxy,
  type LlmProxy,
} from "../../integration/llmReplay/proxy";

class Skipped extends Error {}

describe("liveLlm", () => {
  let proxy: LlmProxy;
  let context: TestContext;
  let finishers: (() => void)[];

  const run = (body: () => Promise<void>) =>
    liveLlm("openai", "needs log-probabilities", body)(context);
  // What vitest does when the test ends: passed, failed or timed out.
  const finish = () => finishers.forEach((finisher) => finisher());
  const testId = () => process.env.OPENAI_API_KEY!.slice(LIVE_KEY.length + 1);

  beforeEach(async () => {
    proxy = await startLlmProxy({});
    finishers = [];
    vi.stubEnv("OPIK_TEST_LLM_PROXY_URL", proxy.url);
    vi.stubEnv("OPENAI_API_KEY", "placeholder-from-setup");
    context = {
      skip: vi.fn((note?: string) => {
        throw new Skipped(note);
      }),
      onTestFinished: vi.fn((finisher: () => void) => finishers.push(finisher)),
    } as unknown as TestContext;
  });

  afterEach(async () => {
    vi.unstubAllEnvs();
    await proxy.close();
  });

  describe("behind the proxy", () => {
    beforeEach(() => {
      vi.stubEnv("OPIK_TEST_LLM_OPENAI_MODE", "replay");
      vi.stubEnv("OPIK_TEST_LLM_OPENAI_LIVE", "true");
    });

    it("skips with the reason when the proxy has no real key", async () => {
      vi.stubEnv("OPIK_TEST_LLM_OPENAI_LIVE", "false");
      const body = vi.fn(async () => {});

      await expect(run(body)).rejects.toThrow(
        "needs the real openai API (needs log-probabilities) and OPENAI_API_KEY is not set",
      );
      expect(body).not.toHaveBeenCalled();
    });

    it("marks the test's calls live with its own id, then restores the key when the test ends", async () => {
      let keyInTest: string | undefined;

      await run(async () => {
        keyInTest = process.env.OPENAI_API_KEY;
      });
      finish();

      expect(keyInTest).toMatch(new RegExp(`^${LIVE_KEY}:[0-9a-f-]{36}$`));
      expect(process.env.OPENAI_API_KEY).toBe("placeholder-from-setup");
    });

    it("restores the key when a timed-out test ends, and a late body does not undo it", async () => {
      let release!: () => void;
      const pending = run(async () => {
        const id = testId();
        await new Promise<void>((resolve) => (release = resolve));
        proxy.live.push({
          at: Date.now(),
          test: id,
          providerFailed: true,
          description: "openai answered 503",
        });
        throw new Error("late failure");
      });

      finish();
      expect(process.env.OPENAI_API_KEY).toBe("placeholder-from-setup");

      vi.stubEnv("OPENAI_API_KEY", `${LIVE_KEY}:next-attempt`);
      release();
      await expect(pending).rejects.toThrow(Skipped);
      expect(process.env.OPENAI_API_KEY).toBe(`${LIVE_KEY}:next-attempt`);
    });

    it("skips a failure that came after the provider failed this test's last request", async () => {
      await expect(
        run(async () => {
          proxy.live.push({
            at: Date.now(),
            test: testId(),
            providerFailed: true,
            description: "openai answered 429",
          });
          throw new Error("assertion failed");
        }),
      ).rejects.toThrow(/last request on its own side.*openai answered 429/);
      expect(process.env.OPENAI_API_KEY).toBe("placeholder-from-setup");
    });

    it("fails when the provider recovered before the test failed", async () => {
      await expect(
        run(async () => {
          for (const providerFailed of [true, false]) {
            proxy.live.push({
              at: Date.now(),
              test: testId(),
              providerFailed,
              description: "",
            });
          }
          throw new Error("assertion failed");
        }),
      ).rejects.toThrow("assertion failed");
      expect(context.skip).not.toHaveBeenCalled();
    });

    it("fails with the test's own error when the proxy cannot be asked", async () => {
      vi.stubEnv("OPIK_TEST_LLM_PROXY_URL", "http://127.0.0.1:9");

      await expect(
        run(async () => {
          throw new Error("assertion failed");
        }),
      ).rejects.toThrow("assertion failed");
    });

    it("fails when only another test's request failed on the provider's side", async () => {
      proxy.live.push({
        at: Date.now(),
        test: "another-test",
        providerFailed: true,
        description: "openai answered 500",
      });

      await expect(
        run(async () => {
          throw new Error("assertion failed");
        }),
      ).rejects.toThrow("assertion failed");
      expect(context.skip).not.toHaveBeenCalled();
    });
  });

  describe("without the proxy (live mode)", () => {
    it("skips without a key", async () => {
      vi.stubEnv("OPENAI_API_KEY", undefined);

      await expect(run(async () => {})).rejects.toThrow(Skipped);
    });

    it("runs with the real key untouched", async () => {
      let keyInTest: string | undefined;

      await run(async () => {
        keyInTest = process.env.OPENAI_API_KEY;
      });

      expect(keyInTest).toBe("placeholder-from-setup");
      expect(context.onTestFinished).not.toHaveBeenCalled();
    });
  });
});

import { describe, expect, it } from "vitest";
import { planLlmCalls } from "../../integration/llmReplay/globalSetup";

const recordings = () => true;
const noRecordings = () => false;

describe("planLlmCalls", () => {
  it("replays without keys; live tests skip and requests without a recording fail", () => {
    const { plan, summary } = planLlmCalls({}, recordings);

    expect(plan).toEqual({
      openai: { mode: "replay", upstream: undefined, liveKey: undefined },
      anthropic: { mode: "replay", upstream: undefined, liveKey: undefined },
    });
    expect(summary).toContain(
      "no OPENAI_API_KEY: live tests skip, requests without a recording fail",
    );
  });

  it("replays with keys, which live tests and requests without a recording use", () => {
    const { plan } = planLlmCalls(
      {
        OPENAI_API_KEY: "k1",
        ANTHROPIC_API_KEY: "k2",
      },
      recordings,
    );

    expect(plan.openai).toMatchObject({ mode: "replay", liveKey: "k1" });
    expect(plan.anthropic).toMatchObject({ mode: "replay", liveKey: "k2" });
  });

  it("proxies a provider that has a key and no recordings", () => {
    const { plan } = planLlmCalls({ OPENAI_API_KEY: "k1" }, noRecordings);

    expect(plan).toEqual({
      openai: { mode: "replay", upstream: undefined, liveKey: "k1" },
    });
  });

  it("leaves a provider with no key and no recordings to skip, and says why", () => {
    const { plan, summary } = planLlmCalls({}, noRecordings);

    expect(plan).toEqual({});
    expect(summary).toContain(
      "openai off (no OPENAI_API_KEY and no recordings: its tests skip)",
    );
  });

  it("records only the providers that have a key", () => {
    const { plan } = planLlmCalls(
      {
        OPIK_TEST_LLM_RECORD: "all",
        OPENAI_API_KEY: "k1",
        OPENAI_BASE_URL: "http://up",
      },
      recordings,
    );

    expect(plan).toEqual({
      openai: {
        mode: "record",
        upstream: "http://up",
        liveKey: "k1",
        onlyMissing: false,
      },
    });
  });

  it("records only the requests that have no recording", () => {
    const { plan } = planLlmCalls(
      { OPIK_TEST_LLM_RECORD: "missing", OPENAI_API_KEY: "k1" },
      recordings,
    );

    expect(plan.openai?.onlyMissing).toBe(true);
  });

  it("refuses an unknown record value", () => {
    expect(() =>
      planLlmCalls(
        { OPIK_TEST_LLM_RECORD: "true", OPENAI_API_KEY: "k1" },
        recordings,
      ),
    ).toThrow(/must be missing or all/);
  });

  it("refuses to record without a key", () => {
    expect(() =>
      planLlmCalls({ OPIK_TEST_LLM_RECORD: "missing" }, recordings),
    ).toThrow(/needs OPENAI_API_KEY or ANTHROPIC_API_KEY/);
  });
});

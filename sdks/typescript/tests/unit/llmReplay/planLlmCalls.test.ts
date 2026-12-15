import { describe, expect, it } from "vitest";
import { planLlmCalls } from "../../integration/llmReplay/globalSetup";

const recordings = () => true;
const noRecordings = () => false;

describe("planLlmCalls", () => {
  it("replays on a pull request without keys, and live tests skip", () => {
    const { plan, summary } = planLlmCalls({}, recordings);

    expect(plan).toEqual({
      openai: { mode: "replay", upstream: undefined, liveKey: undefined },
      anthropic: { mode: "replay", upstream: undefined, liveKey: undefined },
    });
    expect(summary).toContain("live tests skip: no OPENAI_API_KEY");
  });

  it("replays on a pull request with keys, which only live tests use", () => {
    const { plan } = planLlmCalls(
      {
        OPIK_TEST_LLM_MODE: "replay",
        OPENAI_API_KEY: "k1",
        ANTHROPIC_API_KEY: "k2",
      },
      recordings,
    );

    expect(plan.openai).toMatchObject({ mode: "replay", liveKey: "k1" });
    expect(plan.anthropic).toMatchObject({ mode: "replay", liveKey: "k2" });
  });

  it("starts no proxy on main and manual runs", () => {
    const { plan, summary } = planLlmCalls(
      { OPIK_TEST_LLM_MODE: "live", OPENAI_API_KEY: "k1" },
      recordings,
    );

    expect(plan).toEqual({});
    expect(summary).toContain("openai live");
    expect(summary).toContain(
      "anthropic off (no ANTHROPIC_API_KEY: its tests skip)",
    );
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

  it("refuses an unknown mode", () => {
    expect(() =>
      planLlmCalls({ OPIK_TEST_LLM_MODE: "stub" }, recordings),
    ).toThrow(/must be replay or live/);
  });
});

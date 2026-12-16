import { describe, expect, it } from "vitest";
import { planLlmCalls } from "../../integration/llmReplay/globalSetup";

const recordings = () => true;
const noRecordings = () => false;
const CI = { CI: "true" };

describe("planLlmCalls", () => {
  it("replays in CI without keys, and live tests skip", () => {
    const { plan, summary } = planLlmCalls(CI, recordings);

    expect(plan).toEqual({
      openai: { mode: "replay", upstream: undefined, liveKey: undefined },
      anthropic: { mode: "replay", upstream: undefined, liveKey: undefined },
    });
    expect(summary).toContain(
      "openai replay (no OPENAI_API_KEY: live tests skip)",
    );
  });

  it("only replays in CI with keys, which live tests use", () => {
    const { plan } = planLlmCalls(
      { ...CI, OPENAI_API_KEY: "k1", ANTHROPIC_API_KEY: "k2" },
      recordings,
    );

    expect(plan.openai).toEqual({
      mode: "replay",
      upstream: undefined,
      liveKey: "k1",
    });
    expect(plan.anthropic).toMatchObject({ mode: "replay", liveKey: "k2" });
  });

  it.each([
    ["GITHUB_ACTIONS", "true"],
    ["CI", "false"],
  ])("treats %s=%s as CI", (name, value) => {
    const { plan } = planLlmCalls(
      { [name]: value, OPENAI_API_KEY: "k1" },
      recordings,
    );

    expect(plan.openai?.mode).toBe("replay");
  });

  it("records missing answers outside CI for the providers that have a key", () => {
    const { plan, summary } = planLlmCalls(
      { OPENAI_API_KEY: "k1" },
      recordings,
    );

    expect(plan).toEqual({
      openai: {
        mode: "record",
        upstream: undefined,
        liveKey: "k1",
        onlyMissing: true,
      },
      anthropic: { mode: "replay", upstream: undefined, liveKey: undefined },
    });
    expect(summary).toContain("openai record missing");
  });

  it("only replays outside CI when asked to", () => {
    const { plan } = planLlmCalls(
      { OPIK_TEST_LLM_RECORD: "none", OPENAI_API_KEY: "k1" },
      recordings,
    );

    expect(plan.openai).toMatchObject({ mode: "replay", liveKey: "k1" });
  });

  it("replays outside CI without a key", () => {
    const { plan } = planLlmCalls({}, recordings);

    expect(plan.openai?.mode).toBe("replay");
  });

  it("leaves a provider with no key and no recordings to skip, and says why", () => {
    const { plan, summary } = planLlmCalls(CI, noRecordings);

    expect(plan).toEqual({});
    expect(summary).toContain(
      "openai off (no OPENAI_API_KEY and no recordings: its tests skip)",
    );
  });

  it("records every request in CI when asked to", () => {
    const { plan } = planLlmCalls(
      {
        ...CI,
        OPIK_TEST_LLM_RECORD: "all",
        OPENAI_API_KEY: "k1",
        OPENAI_BASE_URL: "http://up",
      },
      recordings,
    );

    expect(plan.openai).toEqual({
      mode: "record",
      upstream: "http://up",
      liveKey: "k1",
      onlyMissing: false,
    });
  });

  it("refuses an unknown record value", () => {
    expect(() =>
      planLlmCalls(
        { OPIK_TEST_LLM_RECORD: "true", OPENAI_API_KEY: "k1" },
        recordings,
      ),
    ).toThrow(/must be none, missing or all/);
  });

  it("refuses to record when asked to without a key", () => {
    expect(() =>
      planLlmCalls({ ...CI, OPIK_TEST_LLM_RECORD: "missing" }, recordings),
    ).toThrow(/needs OPENAI_API_KEY or ANTHROPIC_API_KEY/);
  });
});

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const readVersion = async (head: string) => {
  document.head.innerHTML = head;
  return (await import("@/constants/app")).APP_VERSION;
};

describe("APP_VERSION", () => {
  beforeEach(() => {
    vi.resetModules();
  });

  afterEach(() => {
    document.head.innerHTML = "";
  });

  it("is the version in the page", async () => {
    expect(
      await readVersion('<meta name="app-version" content="2.5.21">'),
    ).toBe("2.5.21");
  });

  it("is empty when the page has none", async () => {
    expect(await readVersion("")).toBe("");
  });
});

import { beforeEach, describe, expect, it, vi } from "vitest";
import { CanceledError } from "axios";
import getUserApiKey from "./getUserApiKey";

const api = vi.hoisted(() => ({ get: vi.fn() }));

vi.mock("./api", () => ({ default: api }));

describe("getUserApiKey", () => {
  beforeEach(() => {
    api.get.mockReset();
  });

  it("reads the key from /auth/api-key", async () => {
    api.get.mockResolvedValue({ data: { apiKey: "new-key" } });

    await expect(getUserApiKey()).resolves.toBe("new-key");
    expect(api.get).toHaveBeenCalledTimes(1);
    expect(api.get).toHaveBeenCalledWith("/auth/api-key", {
      signal: undefined,
    });
  });

  it("falls back to /auth/test when /auth/api-key is not served", async () => {
    api.get.mockImplementation((url: string) =>
      url === "/auth/api-key"
        ? Promise.reject(new Error("404"))
        : Promise.resolve({ data: { apiKeys: ["old-key"] } }),
    );

    await expect(getUserApiKey()).resolves.toBe("old-key");
    expect(api.get).toHaveBeenCalledWith("/auth/test", { signal: undefined });
  });

  it("gives no key when neither endpoint has one", async () => {
    api.get.mockImplementation((url: string) =>
      url === "/auth/api-key"
        ? Promise.reject(new Error("404"))
        : Promise.resolve({ data: {} }),
    );

    await expect(getUserApiKey()).resolves.toBe("");
  });

  it("does not fall back when the request is cancelled", async () => {
    const controller = new AbortController();
    controller.abort();
    api.get.mockRejectedValue(new CanceledError());

    await expect(getUserApiKey(controller.signal)).rejects.toBeInstanceOf(
      CanceledError,
    );
    expect(api.get).toHaveBeenCalledTimes(1);
  });
});

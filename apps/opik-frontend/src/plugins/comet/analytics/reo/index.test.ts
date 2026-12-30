import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { loadScript } from "@/plugins/comet/utils";

vi.mock("@/plugins/comet/utils", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/plugins/comet/utils")>()),
  loadScript: vi.fn(),
}));

const user = { username: "admin", type: "github" as const };
const reo = { init: vi.fn(), identify: vi.fn() };
const scriptArrives = async () => {
  window.Reo = reo;
  await Promise.resolve();
};

beforeEach(() => {
  vi.resetModules();
  vi.clearAllMocks();
  vi.mocked(loadScript).mockResolvedValue();
  window.environmentVariablesOverwrite = {
    PRODUCTION: true,
  } as typeof window.environmentVariablesOverwrite;
});

afterEach(() => {
  delete window.Reo;
  delete window.environmentVariablesOverwrite;
});

it("identifies a user who loaded before the Reo script", async () => {
  const { initReo, identifyReoUser } = await import("./index");
  initReo("client");
  identifyReoUser(user);
  expect(reo.identify).not.toHaveBeenCalled();

  await scriptArrives();
  expect(reo.init).toHaveBeenCalledWith({ clientID: "client" });
  expect(reo.identify).toHaveBeenCalledExactlyOnceWith(user);
});

it("does not load Reo on an on-premise install", async () => {
  window.environmentVariablesOverwrite!.ON_PREMISE = true;
  const { initReo } = await import("./index");
  initReo("client");
  expect(loadScript).not.toHaveBeenCalled();
});

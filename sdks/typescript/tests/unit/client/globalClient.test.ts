import {
  describe,
  it,
  expect,
  beforeAll,
  afterAll,
  afterEach,
  vi,
} from "vitest";
import fs from "node:fs";
import { createRequire } from "node:module";
import path from "node:path";
import { pathToFileURL } from "node:url";
import { build } from "tsup";

type Sdk = typeof import("@/index");

// The CommonJS bundle requires ESM-only dependencies (chalk, ora), which older
// Node versions, 18 included, cannot load.
const formats = process.features.require_module
  ? (["esm", "cjs"] as const)
  : (["esm"] as const);

/**
 * Runs against a real bundle: getGlobalClient() loads the client through a lazy
 * require("./Client"), which the bundler resolves and vitest cannot.
 */
describe.each(formats)("global client in the %s build", (format) => {
  let sdk: Sdk;
  let outDir: string;

  beforeAll(async () => {
    // Built inside the package so the external dependencies resolve, as in
    // tests/unit/cli/bin.test.ts.
    const cacheDir = path.resolve("node_modules", ".cache");
    fs.mkdirSync(cacheDir, { recursive: true });
    outDir = fs.mkdtempSync(path.join(cacheDir, "opik-global-client-"));
    await build({
      config: false,
      entry: { index: "src/opik/index.ts" },
      format: [format],
      noExternal: ["url-join"],
      outDir,
      silent: true,
    });
    fs.writeFileSync(
      path.join(outDir, "package.json"),
      JSON.stringify({ type: "module" }),
    );

    sdk =
      format === "esm"
        ? await import(pathToFileURL(path.join(outDir, "index.js")).href)
        : createRequire(import.meta.url)(path.join(outDir, "index.cjs"));
    sdk.disableLogger();
  }, 60_000);

  afterAll(() => {
    fs.rmSync(outDir, { recursive: true, force: true });
  });

  afterEach(() => {
    sdk.resetGlobalClient();
    vi.restoreAllMocks();
  });

  it("creates the client once and recreates it after a reset", () => {
    const client = sdk.getGlobalClient();

    expect(client).toBeInstanceOf(sdk.Opik);
    expect(sdk.getGlobalClient()).toBe(client);

    sdk.resetGlobalClient();
    expect(sdk.getGlobalClient()).not.toBe(client);
  });

  it("new Prompt() without a client uses the global client", () => {
    const createPrompt = vi
      .spyOn(sdk.getGlobalClient(), "createPrompt")
      .mockReturnValue(new Promise(() => {}));

    const prompt = new sdk.Prompt({
      name: "greeting",
      prompt: "Hello {{name}}",
    });

    expect(prompt.format({ name: "World" })).toBe("Hello World");
    expect(createPrompt).toHaveBeenCalledOnce();
  });

  it("new ChatPrompt() without a client uses the global client", () => {
    const createChatPrompt = vi
      .spyOn(sdk.getGlobalClient(), "createChatPrompt")
      .mockReturnValue(new Promise(() => {}));

    const prompt = new sdk.ChatPrompt({
      name: "greeting",
      messages: [{ role: "user", content: "Hello {{name}}" }],
    });

    expect(prompt.format({ name: "World" })).toEqual([
      { role: "user", content: "Hello World" },
    ]);
    expect(createChatPrompt).toHaveBeenCalledOnce();
  });
});

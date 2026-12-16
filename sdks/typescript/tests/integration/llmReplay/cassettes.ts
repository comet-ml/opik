import { createHash } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

export const PROVIDERS = {
  openai: {
    apiKeyEnv: "OPENAI_API_KEY",
    baseUrlEnv: "OPENAI_BASE_URL",
    upstream: "https://api.openai.com/v1",
    keyHeader: "authorization",
    keyPrefix: "Bearer ",
  },
  anthropic: {
    apiKeyEnv: "ANTHROPIC_API_KEY",
    baseUrlEnv: "ANTHROPIC_BASE_URL",
    upstream: "https://api.anthropic.com/v1",
    keyHeader: "x-api-key",
    keyPrefix: "",
  },
} as const;

// Placeholder keys the test workers send to the proxy instead of a real key.
// LIVE_KEY asks the proxy to send that request to the provider itself.
export const REPLAY_KEY = "llm-replay";
export const LIVE_KEY = "llm-live";

export type Provider = keyof typeof PROVIDERS;

export const DEFAULT_CASSETTES_DIR = fileURLToPath(
  new URL("./cassettes", import.meta.url),
);

export interface Cassette {
  request: { method: string; path: string; body: unknown };
  response: { status: number; contentType: string; body: unknown };
}

const MAX_STORED_STRING = 10_000;

function sha256(text: string): string {
  return createHash("sha256").update(text).digest("hex");
}

function sortKeys(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(sortKeys);
  if (value && typeof value === "object") {
    return Object.fromEntries(
      Object.entries(value)
        .sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))
        .map(([key, child]) => [key, sortKeys(child)]),
    );
  }
  return value;
}

// Very long strings (inline images) are part of the key but not of the stored
// request, which is only there for a person to read.
function shorten(value: unknown): unknown {
  if (typeof value === "string" && value.length > MAX_STORED_STRING) {
    return `<${value.length} chars, sha256 ${sha256(value).slice(0, 12)}>`;
  }
  if (Array.isArray(value)) return value.map(shorten);
  if (value && typeof value === "object") {
    return Object.fromEntries(
      Object.entries(value).map(([key, child]) => [key, shorten(child)]),
    );
  }
  return value;
}

export function parseBody(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return text;
  }
}

// The same request always gets the same key, whatever order its fields are in.
export function cassetteKey(
  method: string,
  path: string,
  body: string,
): string {
  const canonical = JSON.stringify(sortKeys(parseBody(body)));
  return sha256(`${method} ${path}\n${canonical}`).slice(0, 20);
}

export class CassetteStore {
  constructor(
    private readonly dir: string = DEFAULT_CASSETTES_DIR,
    private readonly secrets: string[] = [],
  ) {}

  private file(provider: Provider, key: string): string {
    return path.join(this.dir, provider, `${key}.json`);
  }

  has(provider: Provider): boolean {
    const dir = path.join(this.dir, provider);
    return (
      fs.existsSync(dir) &&
      fs.readdirSync(dir).some((name) => name.endsWith(".json"))
    );
  }

  read(provider: Provider, key: string): Cassette | undefined {
    const file = this.file(provider, key);
    return fs.existsSync(file)
      ? (JSON.parse(fs.readFileSync(file, "utf8")) as Cassette)
      : undefined;
  }

  write(provider: Provider, key: string, cassette: Cassette): void {
    const stored: Cassette = {
      request: { ...cassette.request, body: shorten(cassette.request.body) },
      response: cassette.response,
    };
    const text = `${JSON.stringify(stored, null, 2)}\n`;
    if (
      this.secrets.some((secret) => secret.length >= 8 && text.includes(secret))
    ) {
      throw new Error(
        `Refusing to record ${cassette.request.method} ${cassette.request.path}: it contains a credential`,
      );
    }

    const file = this.file(provider, key);
    fs.mkdirSync(path.dirname(file), { recursive: true });
    const temporary = `${file}.${process.pid}.tmp`;
    fs.writeFileSync(temporary, text);
    fs.renameSync(temporary, file);
  }

  // The keys of the recordings a full run did not ask for.
  unused(provider: Provider, used: Set<string>): string[] {
    const dir = path.join(this.dir, provider);
    return fs.existsSync(dir)
      ? fs
          .readdirSync(dir)
          .filter((name) => name.endsWith(".json"))
          .map((name) => name.slice(0, -5))
          .filter((key) => !used.has(key))
      : [];
  }

  // Deletes the recordings a full run did not ask for; returns how many.
  prune(provider: Provider, used: Set<string>): number {
    const stale = this.unused(provider, used);
    for (const key of stale) fs.rmSync(this.file(provider, key));
    return stale.length;
  }
}

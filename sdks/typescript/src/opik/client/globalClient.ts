import type { OpikClient } from "./Client";

let _globalClient: OpikClient | null = null;

export function getGlobalClient(): OpikClient {
  if (!_globalClient) {
    // eslint-disable-next-line @typescript-eslint/no-require-imports
    const { OpikClient } = require("./Client") as typeof import("./Client");
    _globalClient = new OpikClient();
  }
  return _globalClient;
}

export function setGlobalClient(client: OpikClient): void {
  _globalClient = client;
}

export function resetGlobalClient(): void {
  _globalClient = null;
}

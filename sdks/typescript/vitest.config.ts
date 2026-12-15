import { configDefaults, ViteUserConfig } from "vitest/config";
import tsconfigPaths from "vite-tsconfig-paths";
import "dotenv/config"; // Load .env file

const config = {
  plugins: [tsconfigPaths()],
  test: {
    globals: true,
    environment: "node",
    setupFiles: ["./tests/setup.ts"],
    env: {
      OPIK_API_KEY: process.env.OPIK_API_KEY || "test-api-key",
      OPIK_CONFIG_PATH: "/dev/null",
      // Pass through OPIK_URL_OVERRIDE for local testing (only if set)
      ...(process.env.OPIK_URL_OVERRIDE && {
        OPIK_URL_OVERRIDE: process.env.OPIK_URL_OVERRIDE,
      }),
    },
    projects: [
      {
        extends: true,
        test: {
          name: "unit",
          include: ["tests/**/*.test.ts"],
          exclude: [...configDefaults.exclude, "tests/integration/**"],
        },
      },
      {
        // Their LLM calls go through a local record/replay proxy, see
        // "LLM calls" in design/TESTING.md.
        extends: true,
        test: {
          name: "integration",
          include: ["tests/integration/**/*.test.ts"],
          setupFiles: ["./tests/integration/llmReplay/setup.ts"],
          globalSetup: ["./tests/integration/llmReplay/globalSetup.ts"],
        },
      },
    ],
  },
} satisfies ViteUserConfig;

export default config;

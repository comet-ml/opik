/// <reference types="vitest/config" />
import react from "@vitejs/plugin-react-swc";
import * as fs from "fs";
import * as path from "path";
import { defineConfig, loadEnv, Plugin, UserConfig } from "vite";
import svgr from "vite-plugin-svgr";

// https://vitejs.dev/config https://vitest.dev/config
// dev-runner links the local engine build over node_modules/opik-genui. The
// dev server neither watches through that link nor lets the browser revalidate
// a dependency, so reload the page when the engine's watch build writes a new
// dist and serve the linked files without the immutable cache header.
const genuiReload = (): Plugin => ({
  name: "opik-genui-reload",
  apply: "serve",
  configureServer(server) {
    const dist = path.resolve(
      import.meta.dirname,
      "node_modules/opik-genui/dist",
    );
    if (!fs.existsSync(dist)) return;
    const linked = fs.realpathSync(dist);
    if (linked === dist) return;
    server.middlewares.use((req, res, next) => {
      if (req.url?.includes("/node_modules/opik-genui/")) {
        const setHeader = res.setHeader.bind(res);
        res.setHeader = (name, value) =>
          setHeader(
            name,
            name.toLowerCase() === "cache-control" ? "no-cache" : value,
          );
      }
      next();
    });
    let timer: ReturnType<typeof setTimeout> | undefined;
    server.watcher.add(linked);
    server.watcher.on("all", (_event, file) => {
      if (!file.startsWith(linked)) return;
      clearTimeout(timer);
      timer = setTimeout(() => {
        server.moduleGraph.invalidateAll();
        server.ws.send({ type: "full-reload" });
      }, 300);
    });
  },
});

// The page carries the version, and src/constants/app.ts reads it there. In the code it would rename our files on every
// release, and the browser would download them again even when nothing else changed.
const appVersion = (version = ""): Plugin => ({
  name: "opik-app-version",
  transformIndexHtml: () => [
    {
      tag: "meta",
      attrs: { name: "app-version", content: version },
      injectTo: "head",
    },
  ],
});

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), "");

  // Support dynamic ports for multi-worktree development
  // VITE_DEV_PORT: Frontend dev server port (default: 5174)
  // VITE_BACKEND_PORT: Backend server port for proxy target (default: 8080)
  // VITE_OPIK_AI_BACKEND_PORT: AI backend server port for proxy target (default: 8081)
  const devPort = parseInt(env.VITE_DEV_PORT || "5174", 10);
  const backendPort = parseInt(env.VITE_BACKEND_PORT || "8080", 10);
  const opikAiBackendPort = parseInt(
    env.VITE_OPIK_AI_BACKEND_PORT || "8081",
    10,
  );
  const assistantPort = parseInt(env.VITE_ASSISTANT_SIDEBAR_PORT || "3333", 10);
  const assistantApiPort = parseInt(env.VITE_ASSISTANT_API_PORT || "9080", 10);
  // ai-cost-backend (cost-api) — serves the AI Spend API. dev-runner sets the
  // port; default matches cost-api's own default.
  const aiCostBackendPort = parseInt(
    env.VITE_AI_COST_BACKEND_PORT || "8000",
    10,
  );

  return {
    base: env.VITE_BASE_URL || "/",
    plugins: [
      svgr({
        svgrOptions: {
          icon: true,
        },
      }),
      react(),
      genuiReload(),
      appVersion(env.VITE_APP_VERSION),
    ],
    test: {
      globals: true,
      environment: "happy-dom",
      setupFiles: ".vitest/setup",
      include: ["**/*.test.{ts,tsx}"],
      // Runs each test file in a fresh VM context inside a long-lived worker,
      // instead of a new worker and happy-dom per file: ~3.5x faster.
      pool: "vmThreads",
      // A worker frees its VM contexts only when it is recycled at this limit.
      // The default (1/maxWorkers of system memory) lets the workers fill a CI
      // runner; 512MB keeps a 4-worker run near 2.5GB at the same speed.
      vmMemoryLimit: "512MB",
      server: {
        deps: {
          // khroma, a mermaid dependency, imports ".//index.js". The VM module
          // loader keeps the empty path segment and then cannot resolve the
          // module's own relative imports, so let Vite load both packages.
          inline: ["mermaid", "khroma"],
        },
      },
    },
    resolve: {
      preserveSymlinks: true,
      alias: {
        "@": path.resolve(import.meta.dirname, "./src"),
      },
    },
    build: {
      // Lightning CSS (the Vite 8 default) rounds values to 5 digits, which moves
      // Tailwind Typography line-heights (1.3333333 -> 1.33333) off by a pixel.
      cssMinify: "esbuild",
      rolldownOptions: {
        output: {
          codeSplitting: {
            // Files that change less often than our code, so that after a release the browser keeps them and only
            // downloads our code again. `$initial` leaves out what already loads on demand.
            groups: [
              {
                name: "lib",
                // Not the stylesheets: Tailwind's changes with our classes, which would rename the file.
                test: /node_modules\/(?!.*\.css)/,
                tags: ["$initial"],
              },
              { name: "prices", test: /src\/data\//, tags: ["$initial"] },
            ],
          },
        },
      },
    },
    optimizeDeps: {
      exclude: ["opik-genui"],
    },
    server: {
      host: "0.0.0.0",
      port: devPort,
      // Proxy /api/* to backend, stripping the /api prefix (mirrors production nginx)
      // Example: /api/v1/projects -> http://localhost:8080/v1/projects
      proxy: {
        // AI Spend → local cost-api. Declared before /api so this longer
        // prefix wins (mirrors the prod nginx ai-spend divert). The plugin
        // always targets cost-api; the opik-backend ai-spend endpoints are
        // being retired. /api/v1/private/ai-spend/X -> :port/cost-api/v1/private/ai-spend/X
        "/api/v1/private/ai-spend": {
          target: `http://localhost:${aiCostBackendPort}`,
          changeOrigin: true,
          rewrite: (p) => p.replace(/^\/api/, "/cost-api"),
        },
        "/api": {
          target: `http://localhost:${backendPort}`,
          changeOrigin: true,
          rewrite: (requestPath) => requestPath.replace(/^\/api/, ""),
        },
        "/opik-ai": {
          target: `http://localhost:${opikAiBackendPort}`,
          changeOrigin: true,
        },
        "/assistant-api": {
          target: `http://localhost:${assistantApiPort}`,
          changeOrigin: true,
          rewrite: (p) => p.replace(/^\/assistant-api/, ""),
        },
        "/assistant": {
          target: `http://localhost:${assistantPort}`,
          changeOrigin: true,
          rewrite: (p) => p.replace(/^\/assistant/, ""),
        },
      },
    },
  } satisfies UserConfig;
});

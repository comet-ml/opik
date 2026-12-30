import { createRoot } from "react-dom/client";

import "tailwindcss/tailwind.css";

import { Suspense } from "react";
import usePluginsStore from "@/store/PluginsStore";
import Loader from "@/shared/Loader/Loader";
import { runLocalStorageMigrations } from "@/lib/ls-migrations";
import { handlePreloadError } from "@/lib/chunk-load-recovery";
import RouteErrorFallback from "@/v2/layout/RouteErrorFallback/RouteErrorFallback";

import "./main.scss";
import "./styles/chart-tokens/widget-tokens.css";
import "./styles/chart-tokens/chart-skeleton.css";

// other styles
import "react18-json-view/src/style.css";
import "react18-json-view/src/dark.css";

window.addEventListener("vite:preloadError", handlePreloadError);

const container = document.getElementById("root") as HTMLDivElement;
const root = createRoot(container);

async function bootstrap() {
  await usePluginsStore.getState().setupPlugins();
  runLocalStorageMigrations();
  root.render(<Loader />);
  try {
    // Not a static import: it would create the router before PostHog starts, and page changes would go unrecorded.
    // Not React.lazy: React keeps a Suspense fallback on screen for at least 300 ms.
    const { default: V2App } = await import("@/v2/App");
    root.render(
      <Suspense fallback={<Loader />}>
        <V2App />
      </Suspense>,
    );
  } catch (error) {
    // chunk-load-recovery reports it, and reloads the page when a release replaced the file.
    root.render(
      <RouteErrorFallback
        error={error as Error}
        reset={() => window.location.reload()}
      />,
    );
  }
}

void bootstrap();

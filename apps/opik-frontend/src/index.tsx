import { createRoot } from "react-dom/client";

import "tailwindcss/tailwind.css";

import { Suspense } from "react";
import usePluginsStore from "@/store/PluginsStore";
import Loader from "@/shared/Loader/Loader";
import { runLocalStorageMigrations } from "@/lib/ls-migrations";
import { handlePreloadError } from "@/lib/chunk-load-recovery";

import "./main.scss";
import "./styles/chart-tokens/widget-tokens.css";
import "./styles/chart-tokens/chart-skeleton.css";

// other styles
import "react18-json-view/src/style.css";
import "react18-json-view/src/dark.css";

// After the styles above, so that the styles the app brings keep their place.
import V2App from "@/v2/App";

window.addEventListener("vite:preloadError", handlePreloadError);

const container = document.getElementById("root") as HTMLDivElement;
const root = createRoot(container);

async function bootstrap() {
  await usePluginsStore.getState().setupPlugins();
  runLocalStorageMigrations();
  root.render(
    <Suspense fallback={<Loader />}>
      <V2App />
    </Suspense>,
  );
}

void bootstrap();

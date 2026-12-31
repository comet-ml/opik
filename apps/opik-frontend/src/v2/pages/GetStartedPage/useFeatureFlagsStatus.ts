import { useEffect, useState } from "react";
import { usePostHog } from "posthog-js/react";
import useHasApiKeys from "@/hooks/useHasApiKeys";
import useAnalyticsStore from "@/store/AnalyticsStore";

// PostHog can be slow or blocked, and the page has to open anyway.
const MAX_WAIT_MS = 1000;

// Tells a page that depends on a flag when to draw, so it does not draw one
// layout and then jump to the other. "timed-out" is final: a later answer must
// not change a page that is already in use.
const useFeatureFlagsStatus = (): "waiting" | "ready" | "timed-out" => {
  const posthog = usePostHog();
  const hasApiKeys = useHasApiKeys();
  const isConfigLoaded = useAnalyticsStore((state) => state.isReady);
  const [result, setResult] = useState<"ready" | "timed-out">();

  // Comet starts PostHog when its config arrives, and only if the config has a
  // key. Open-source Opik never starts it.
  const isWaiting = posthog.__loaded
    ? !posthog.featureFlags.hasLoadedFlags
    : hasApiKeys && !isConfigLoaded;
  const status = result ?? (isWaiting ? "waiting" : "ready");

  useEffect(() => {
    if (status !== "waiting") return;

    const timeout = setTimeout(() => setResult("timed-out"), MAX_WAIT_MS);
    const unsubscribe = posthog.onFeatureFlags(() => setResult("ready"));

    return () => {
      clearTimeout(timeout);
      unsubscribe();
    };
  }, [status, posthog]);

  return status;
};

export default useFeatureFlagsStatus;

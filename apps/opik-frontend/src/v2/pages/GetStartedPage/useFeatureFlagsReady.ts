import { useEffect, useState } from "react";
import { usePostHog } from "posthog-js/react";
import useHasApiKeys from "@/hooks/useHasApiKeys";
import useAnalyticsStore from "@/store/AnalyticsStore";

// PostHog can be slow or blocked, and the page has to open anyway.
const MAX_WAIT_MS = 1000;

// False while PostHog has not answered yet, so a page that depends on a flag
// does not draw one layout and then jump to the other.
const useFeatureFlagsReady = () => {
  const posthog = usePostHog();
  const hasApiKeys = useHasApiKeys();
  const isConfigLoaded = useAnalyticsStore((state) => state.isReady);
  const [isSettled, setIsSettled] = useState(false);

  // Comet starts PostHog when its config arrives, and only if the config has a
  // key. Open-source Opik never starts it.
  const isWaiting = posthog.__loaded
    ? !posthog.featureFlags.hasLoadedFlags
    : hasApiKeys && !isConfigLoaded;
  const isReady = isSettled || !isWaiting;

  useEffect(() => {
    if (isReady) return;

    const timeout = setTimeout(() => setIsSettled(true), MAX_WAIT_MS);
    const unsubscribe = posthog.onFeatureFlags(() => setIsSettled(true));

    return () => {
      clearTimeout(timeout);
      unsubscribe();
    };
  }, [isReady, posthog]);

  return isReady;
};

export default useFeatureFlagsReady;

import { useEffect, useState } from "react";
import { usePostHog } from "posthog-js/react";

// PostHog can be slow or blocked, and the page has to open anyway.
const MAX_WAIT_MS = 1000;

// False while PostHog has not answered yet, so a page that depends on a flag
// does not draw one layout and then jump to the other.
const useFeatureFlagsReady = () => {
  const posthog = usePostHog();
  const [isReady, setIsReady] = useState(
    // Self-hosted installs never start PostHog: there is nothing to wait for.
    () => !posthog.__loaded || posthog.featureFlags.hasLoadedFlags,
  );

  useEffect(() => {
    if (isReady) return;

    const timeout = setTimeout(() => setIsReady(true), MAX_WAIT_MS);
    const unsubscribe = posthog.onFeatureFlags(() => setIsReady(true));

    return () => {
      clearTimeout(timeout);
      unsubscribe();
    };
  }, [isReady, posthog]);

  return isReady;
};

export default useFeatureFlagsReady;

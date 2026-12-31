import { useEffect, useState } from "react";
import { usePostHog } from "posthog-js/react";
import useHasApiKeys from "@/hooks/useHasApiKeys";

// PostHog can be slow or blocked, and the page has to open anyway.
const MAX_WAIT_MS = 1000;

// False while PostHog has not answered yet, so a page that depends on a flag
// does not draw one layout and then jump to the other.
//
// Comet starts PostHog when config.js arrives, which can be after this page. An
// install without a PostHog key, or without sign-in, never starts it, so there
// is nothing to wait for.
const useFeatureFlagsReady = () => {
  const posthog = usePostHog();
  const hasApiKeys = useHasApiKeys();
  const [isReady, setIsReady] = useState(() =>
    posthog.__loaded
      ? posthog.featureFlags.hasLoadedFlags
      : !hasApiKeys || !!window.environmentVariablesOverwrite,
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

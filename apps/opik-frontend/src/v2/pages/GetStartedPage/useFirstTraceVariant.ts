import { useEffect, useState } from "react";
import type { PostHog } from "posthog-js";
import { usePostHog } from "posthog-js/react";
import useHasApiKeys from "@/hooks/useHasApiKeys";
import useAnalyticsStore from "@/store/AnalyticsStore";
import { FIRST_TRACE_FEATURE_FLAG_KEY } from "@/v2/pages-shared/onboarding/useOnboardingFlow";

type Variant = "test" | "control";

// PostHog can be slow or blocked, and the page has to open anyway.
const MAX_WAIT_MS = 1000;

// Decided once and kept until the browser loads the app again, so a late answer
// never changes a page that is in use, or that somebody comes back to.
let decided: Variant | undefined;

// Reading the flag counts the person in the test.
const readFlag = (posthog: PostHog): Variant =>
  posthog.getFeatureFlag(FIRST_TRACE_FEATURE_FLAG_KEY) === "test"
    ? "test"
    : "control";

// An answer that is slow or fails while the page waits means "control", without
// counting the person.
const useFirstTraceVariant = (): Variant | "waiting" => {
  const posthog = usePostHog();
  const hasApiKeys = useHasApiKeys();
  const isConfigLoaded = useAnalyticsStore((state) => state.isReady);

  const [variant, setVariant] = useState(() => {
    if (posthog.__loaded && posthog.featureFlags.hasLoadedFlags) {
      decided ??= readFlag(posthog);
    }
    return decided;
  });

  // Comet starts PostHog when its config arrives, and only if the config has a
  // key. Open-source Opik never starts it.
  const canAnswer = posthog.__loaded || (hasApiKeys && !isConfigLoaded);
  const isWaiting = !variant && canAnswer;

  useEffect(() => {
    if (!isWaiting) return;

    const decide = (getVariant: () => Variant) => {
      decided ??= getVariant();
      setVariant(decided);
    };
    const timeout = setTimeout(() => decide(() => "control"), MAX_WAIT_MS);
    const unsubscribe = posthog.onFeatureFlags((_flags, _variants, context) =>
      decide(() => (context?.errorsLoading ? "control" : readFlag(posthog))),
    );

    return () => {
      clearTimeout(timeout);
      unsubscribe();
    };
  }, [isWaiting, posthog]);

  return isWaiting ? "waiting" : (variant ?? "control");
};

export default useFirstTraceVariant;

import { useCallback } from "react";
import { useFeatureFlagVariantKey } from "posthog-js/react";
import { OpikEventName, trackEvent } from "@/lib/analytics/tracking";

export const AI_ASSISTED_OPIK_SKILLS_FEATURE_FLAG_KEY =
  "onboarding-integrations-3-options";

export const DEFAULT_ONBOARDING_FLOW = "manual";

export const OPIK_SKILLS_ONBOARDING_FLOW = "control";

export const useOnboardingFlow = () =>
  useFeatureFlagVariantKey(AI_ASSISTED_OPIK_SKILLS_FEATURE_FLAG_KEY) ??
  DEFAULT_ONBOARDING_FLOW;

export const useTrackOnboardingEvent = () => {
  const flow = useOnboardingFlow();
  return useCallback(
    (event: OpikEventName, properties?: Record<string, unknown>) =>
      trackEvent(event, { ...properties, flow }),
    [flow],
  );
};

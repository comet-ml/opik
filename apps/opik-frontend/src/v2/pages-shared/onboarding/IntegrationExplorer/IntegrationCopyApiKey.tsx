import React from "react";
import ApiKeyCopyButton from "@/shared/ApiKeyCopyButton/ApiKeyCopyButton";
import { OpikEvent } from "@/lib/analytics/tracking";
import { useTrackOnboardingEvent } from "@/v2/pages-shared/onboarding/useOnboardingFlow";
import { useIntegrationExplorer } from "./IntegrationExplorerContext";

const IntegrationCopyApiKey: React.FunctionComponent = () => {
  const { source } = useIntegrationExplorer();
  const trackOnboardingEvent = useTrackOnboardingEvent();

  return (
    <ApiKeyCopyButton
      onCopy={() =>
        trackOnboardingEvent(OpikEvent.ONBOARDING_API_KEY_COPIED, {
          location: source,
        })
      }
    />
  );
};

export default IntegrationCopyApiKey;

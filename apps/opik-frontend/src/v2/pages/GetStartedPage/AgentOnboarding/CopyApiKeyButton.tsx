import React, { useEffect, useState } from "react";
import copy from "clipboard-copy";
import { Check, Key } from "lucide-react";
import { Button } from "@/ui/button";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import useUserApiKey from "@/api/auth/useUserApiKey";
import { maskAPIKey } from "@/lib/utils";
import { OpikEvent } from "@/lib/analytics/tracking";
import { useTrackOnboardingEvent } from "@/v2/pages-shared/onboarding/useOnboardingFlow";

const COPIED_ICON_TIMEOUT = 1500;

type CopyApiKeyButtonProps = {
  location: "header" | "integration";
};

const CopyApiKeyButton: React.FC<CopyApiKeyButtonProps> = ({ location }) => {
  const apiKey = useUserApiKey();
  const trackOnboardingEvent = useTrackOnboardingEvent();
  const [copied, setCopied] = useState(false);

  useEffect(() => {
    if (!copied) return;
    const timer = setTimeout(() => setCopied(false), COPIED_ICON_TIMEOUT);
    return () => clearTimeout(timer);
  }, [copied]);

  if (!apiKey) return null;

  const handleCopy = () => {
    copy(apiKey);
    trackOnboardingEvent(OpikEvent.ONBOARDING_API_KEY_COPIED, { location });
    setCopied(true);
  };

  return (
    <TooltipWrapper content="Copy the API key">
      <Button
        variant="outline"
        size="xs"
        className="shrink-0"
        onClick={handleCopy}
        aria-label="Copy the API key"
      >
        {copied ? (
          <Check className="mr-1.5 size-3.5 shrink-0 text-primary" />
        ) : (
          <Key className="mr-1.5 size-3.5 shrink-0 text-amber-500" />
        )}
        <span>{maskAPIKey(apiKey)}</span>
      </Button>
    </TooltipWrapper>
  );
};

export default CopyApiKeyButton;

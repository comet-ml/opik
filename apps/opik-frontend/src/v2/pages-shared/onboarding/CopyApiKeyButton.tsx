import React, { useState } from "react";
import copy from "clipboard-copy";
import { Check, Key } from "lucide-react";
import { Button } from "@/ui/button";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { useUserApiKey } from "@/store/AppStore";
import { maskAPIKey } from "@/lib/utils";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";

const CopyApiKeyButton: React.FC = () => {
  const apiKey = useUserApiKey();
  const [copied, setCopied] = useState(false);

  if (!apiKey) return null;

  const handleCopy = () => {
    copy(apiKey);
    trackEvent(OpikEvent.ONBOARDING_API_KEY_COPIED);
    setCopied(true);
    setTimeout(() => setCopied(false), 1500);
  };

  return (
    <TooltipWrapper content="Copy the API key">
      <Button
        variant="outline"
        size="xs"
        className="shrink-0"
        onClick={handleCopy}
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

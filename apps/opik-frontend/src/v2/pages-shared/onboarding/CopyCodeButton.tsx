import React from "react";
import copy from "clipboard-copy";
import { Copy } from "lucide-react";
import { Button } from "@/ui/button";
import { useToast } from "@/ui/use-toast";
import { OpikEvent } from "@/lib/analytics/tracking";
import { useTrackOnboardingEvent } from "./useOnboardingFlow";

type CopyCodeButtonProps = {
  code: string;
  integration: string;
};

const CopyCodeButton: React.FC<CopyCodeButtonProps> = ({
  code,
  integration,
}) => {
  const { toast } = useToast();
  const trackOnboardingEvent = useTrackOnboardingEvent();

  const handleCopy = () => {
    copy(code);
    trackOnboardingEvent(OpikEvent.ONBOARDING_CODE_COPIED, { integration });
    toast({ description: "Code copied to clipboard" });
  };

  return (
    <Button size="xs" onClick={handleCopy}>
      <Copy className="mr-1.5 size-3.5" />
      <span>Copy code</span>
    </Button>
  );
};

export default CopyCodeButton;

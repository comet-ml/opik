import React, { useState } from "react";
import ApiKeyCopyButton from "@/shared/ApiKeyCopyButton/ApiKeyCopyButton";
import CodeHighlighter from "@/shared/CodeHighlighter/CodeHighlighter";
import { SUPPORTED_LANGUAGE } from "@/constants/codeLanguage";
import { Popover, PopoverAnchor, PopoverContent } from "@/ui/popover";
import { PIP_INSTALL_OPIK_COMMAND } from "@/constants/shared";
import { OpikEvent } from "@/lib/analytics/tracking";
import { useTrackOnboardingEvent } from "@/v2/pages-shared/onboarding/useOnboardingFlow";
import { useIntegrationExplorer } from "./IntegrationExplorerContext";

const SETUP_COMMANDS = `${PIP_INSTALL_OPIK_COMMAND}\nopik configure`;

const IntegrationCopyApiKey: React.FunctionComponent = () => {
  const { source } = useIntegrationExplorer();
  const trackOnboardingEvent = useTrackOnboardingEvent();
  const [open, setOpen] = useState(false);

  const handleKeyCopy = (location?: string) => {
    trackOnboardingEvent(OpikEvent.ONBOARDING_API_KEY_COPIED, { location });
    setOpen(true);
  };

  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverAnchor asChild>
        <div>
          <ApiKeyCopyButton onCopy={() => handleKeyCopy(source)} />
        </div>
      </PopoverAnchor>
      <PopoverContent align="start" className="flex w-80 flex-col gap-3">
        <div className="comet-body-s-accented">1. Run in your terminal</div>
        <CodeHighlighter
          data={SETUP_COMMANDS}
          language={SUPPORTED_LANGUAGE.bash}
          onCopy={() =>
            trackOnboardingEvent(OpikEvent.ONBOARDING_SETUP_COPIED, {
              location: source,
            })
          }
        />
        <div className="comet-body-s-accented">
          2. Paste your API key when it asks
        </div>
        {/* Copying the commands replaces the key in the clipboard. */}
        <ApiKeyCopyButton
          id="copy-api-key-button-setup"
          size="xs"
          className="self-start"
          onCopy={() => handleKeyCopy("setup-panel")}
        />
      </PopoverContent>
    </Popover>
  );
};

export default IntegrationCopyApiKey;

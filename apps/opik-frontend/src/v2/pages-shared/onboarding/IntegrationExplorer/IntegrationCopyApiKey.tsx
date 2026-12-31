import React, { useState } from "react";
import { ExternalLink } from "lucide-react";
import ApiKeyCopyButton from "@/shared/ApiKeyCopyButton/ApiKeyCopyButton";
import CodeHighlighter from "@/shared/CodeHighlighter/CodeHighlighter";
import { SUPPORTED_LANGUAGE } from "@/constants/codeLanguage";
import { Button } from "@/ui/button";
import { Popover, PopoverAnchor, PopoverContent } from "@/ui/popover";
import { OpikEvent } from "@/lib/analytics/tracking";
import { useTrackOnboardingEvent } from "@/v2/pages-shared/onboarding/useOnboardingFlow";
import { useIntegrationExplorer } from "./IntegrationExplorerContext";

const SETUP_COMMAND = "uvx opik configure";
const UV_INSTALL_URL =
  "https://docs.astral.sh/uv/getting-started/installation/";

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
          data={SETUP_COMMAND}
          language={SUPPORTED_LANGUAGE.bash}
          onCopy={() =>
            trackOnboardingEvent(OpikEvent.ONBOARDING_SETUP_COPIED, {
              location: source,
            })
          }
        />
        <Button variant="link" size="3xs" className="self-start px-0" asChild>
          <a
            href={UV_INSTALL_URL}
            target="_blank"
            rel="noopener noreferrer"
            onClick={() =>
              trackOnboardingEvent(OpikEvent.ONBOARDING_UV_INSTALL_CLICKED, {
                location: source,
              })
            }
          >
            Install uv
            <ExternalLink className="ml-1 size-3 shrink-0" />
          </a>
        </Button>
        <div className="comet-body-s-accented">
          2. Paste your API key when it asks
        </div>
        {/* Copying the command replaces the key in the clipboard. */}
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

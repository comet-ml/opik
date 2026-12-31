import React from "react";
import { ExternalLink } from "lucide-react";
import CodeHighlighter from "@/shared/CodeHighlighter/CodeHighlighter";
import { SUPPORTED_LANGUAGE } from "@/constants/codeLanguage";
import { Button } from "@/ui/button";
import { OpikEvent } from "@/lib/analytics/tracking";
import { useTrackOnboardingEvent } from "@/v2/pages-shared/onboarding/useOnboardingFlow";

const SETUP_COMMAND = "uvx opik configure";
const UV_INSTALL_URL =
  "https://docs.astral.sh/uv/getting-started/installation/";

type SetupCommandProps = {
  location?: string;
  isLocal?: boolean;
};

const SetupCommand: React.FC<SetupCommandProps> = ({
  location,
  isLocal = false,
}) => {
  const trackOnboardingEvent = useTrackOnboardingEvent();

  return (
    <>
      <CodeHighlighter
        data={isLocal ? `${SETUP_COMMAND} --use_local` : SETUP_COMMAND}
        language={SUPPORTED_LANGUAGE.bash}
        onCopy={() =>
          trackOnboardingEvent(OpikEvent.ONBOARDING_SETUP_COPIED, { location })
        }
      />
      <Button variant="link" size="3xs" className="self-start px-0" asChild>
        <a
          href={UV_INSTALL_URL}
          target="_blank"
          rel="noopener noreferrer"
          onClick={() =>
            trackOnboardingEvent(OpikEvent.ONBOARDING_UV_INSTALL_CLICKED, {
              location,
            })
          }
        >
          Install uv
          <ExternalLink className="ml-1 size-3 shrink-0" />
        </a>
      </Button>
    </>
  );
};

export default SetupCommand;

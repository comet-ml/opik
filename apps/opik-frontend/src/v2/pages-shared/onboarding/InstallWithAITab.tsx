import React from "react";
import { useActiveWorkspaceName } from "@/store/AppStore";
import useUserApiKey from "@/api/auth/useUserApiKey";
import { buildDocsUrl } from "@/v2/lib/utils";
import TimelineStep from "@/shared/TimelineStep/TimelineStep";
import CodeSnippet from "@/shared/CodeSnippet/CodeSnippet";
import { BASE_API_URL } from "@/api/api";
import { maskAPIKey } from "@/lib/utils";
import { OpikEvent } from "@/lib/analytics/tracking";
import OpenPromptButton from "@/v2/pages-shared/onboarding/OpenPromptButton";
import SetupProgressSteps, {
  SetupProgress,
  isSetupStarted,
} from "@/v2/pages-shared/onboarding/SetupProgressSteps";
import { useTrackOnboardingEvent } from "@/v2/pages-shared/onboarding/useOnboardingFlow";

const OPIK_CLOUD_API_URL = "https://www.comet.com/opik/api";
const OPIK_INSTRUMENT_SKILL_URL =
  "https://raw.githubusercontent.com/comet-ml/opik-skills/main/skills/opik-instrument/SKILL.md";

type InstrumentPromptSettings = {
  workspaceName: string;
  projectName: string;
  apiKey?: string;
};

const buildInstrumentPrompt = ({
  workspaceName,
  projectName,
  apiKey,
}: InstrumentPromptSettings) => {
  const apiUrl = new URL(BASE_API_URL, window.location.origin).toString();

  return [
    "Add Opik tracing to my agent and confirm that a trace reaches Opik.",
    "",
    "1. If this folder is not my agent's project, ask me for the project folder before you change anything.",
    `2. Use your opik-instrument skill if you have it. If not, read it at ${OPIK_INSTRUMENT_SKILL_URL}. Follow it with these Opik settings:`,
    ...(apiKey ? [`OPIK_API_KEY=${apiKey}`] : []),
    `OPIK_WORKSPACE=${workspaceName}`,
    ...(projectName ? [`OPIK_PROJECT_NAME=${projectName}`] : []),
    ...(apiUrl !== OPIK_CLOUD_API_URL ? [`OPIK_URL_OVERRIDE=${apiUrl}`] : []),
  ].join("\n");
};

interface InstallWithAITabProps {
  traceReceived: boolean;
  agentName?: string;
  showTraceStep?: boolean;
  progress?: SetupProgress;
  onPromptAction?: () => void;
}

const InstallWithAITab: React.FC<InstallWithAITabProps> = ({
  traceReceived,
  agentName = "",
  showTraceStep = true,
  progress,
  onPromptAction,
}) => {
  const apiKey = useUserApiKey();
  const workspaceName = useActiveWorkspaceName();
  const trackOnboardingEvent = useTrackOnboardingEvent();

  const prompt = buildInstrumentPrompt({
    workspaceName,
    projectName: agentName,
    apiKey,
  });
  const handleSnippetCopy = () => {
    trackOnboardingEvent(OpikEvent.ONBOARDING_PROMPT_ACTION, {
      action: "copy_snippet",
    });
    onPromptAction?.();
  };

  const displayedPrompt = buildInstrumentPrompt({
    workspaceName,
    projectName: agentName,
    apiKey: apiKey && maskAPIKey(apiKey),
  });

  return (
    <div className="flex flex-col gap-4 px-1">
      <div className="flex flex-col">
        <TimelineStep
          number={1}
          isLast={!showTraceStep}
          completed={progress && isSetupStarted(progress)}
        >
          <div className="flex flex-col gap-2.5">
            <div className="flex items-center justify-between gap-2">
              <h4 className="comet-body-s-accented">
                Give this prompt to your coding agent
              </h4>
              <div className="-my-1">
                <OpenPromptButton prompt={prompt} onAction={onPromptAction} />
              </div>
            </div>
            <CodeSnippet
              title="Prompt"
              code={displayedPrompt}
              copyText={prompt}
              onCopy={handleSnippetCopy}
            />
          </div>
        </TimelineStep>

        {showTraceStep && progress && (
          <SetupProgressSteps progress={progress} />
        )}

        {showTraceStep && !progress && (
          <TimelineStep isLast completed={traceReceived}>
            <div className="flex flex-col gap-1">
              <h4 className="comet-body-s-accented text-primary">
                {traceReceived
                  ? "First trace received! You're all set."
                  : "Waiting for first trace…"}
              </h4>
              <p className="comet-body-xs text-muted-slate">
                {traceReceived ? (
                  "Traces are flowing. You can now debug, evaluate, and optimize."
                ) : (
                  <>
                    Connect your agent to Opik for observability, evaluation and
                    optimization.{" "}
                    <a
                      href={buildDocsUrl("/faq", "#troubleshooting")}
                      target="_blank"
                      rel="noopener noreferrer"
                      className="underline hover:text-foreground"
                    >
                      Why isn&apos;t my trace showing?
                    </a>
                  </>
                )}
              </p>
            </div>
          </TimelineStep>
        )}
      </div>
    </div>
  );
};

export default InstallWithAITab;

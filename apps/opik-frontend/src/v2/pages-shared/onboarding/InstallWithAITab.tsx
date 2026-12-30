import React from "react";
import { useActiveWorkspaceName } from "@/store/AppStore";
import { useUserApiKeyState } from "@/api/auth/useUserApiKey";
import { Button } from "@/ui/button";
import { Skeleton } from "@/ui/skeleton";
import { buildDocsUrl } from "@/v2/lib/utils";
import TimelineStep from "@/shared/TimelineStep/TimelineStep";
import CodeSnippet from "@/shared/CodeSnippet/CodeSnippet";
import { maskAPIKey } from "@/lib/utils";
import { OpikEvent } from "@/lib/analytics/tracking";
import OpenPromptButton from "@/v2/pages-shared/onboarding/OpenPromptButton";
import SetupProgressSteps, {
  SetupProgress,
  isSetupStarted,
} from "@/v2/pages-shared/onboarding/SetupProgressSteps";
import { buildInstrumentPrompt } from "@/v2/pages-shared/onboarding/helpers";
import { useTrackOnboardingEvent } from "@/v2/pages-shared/onboarding/useOnboardingFlow";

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
  // The prompt carries the key, so it waits for the key rather than going out without it.
  const { apiKey, isLoading, isError, retry } = useUserApiKeyState();
  const isPromptReady = !isLoading && !isError;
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
              {isPromptReady && (
                <div className="-my-1">
                  <OpenPromptButton prompt={prompt} onAction={onPromptAction} />
                </div>
              )}
            </div>
            {isLoading && <Skeleton className="h-32 w-full" />}
            {isError && (
              <div className="comet-body-xs flex items-center gap-1 text-muted-slate">
                Couldn&apos;t load your API key.
                <Button variant="link" size="3xs" onClick={retry}>
                  Try again
                </Button>
              </div>
            )}
            {isPromptReady && (
              <CodeSnippet
                title="Prompt"
                code={displayedPrompt}
                copyText={prompt}
                onCopy={handleSnippetCopy}
              />
            )}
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

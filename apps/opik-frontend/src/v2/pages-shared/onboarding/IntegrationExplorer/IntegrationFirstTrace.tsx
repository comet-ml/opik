import React from "react";
import { useActiveWorkspaceName } from "@/store/AppStore";
import { useUserApiKeyState } from "@/api/auth/useUserApiKey";
import useHasApiKeys from "@/hooks/useHasApiKeys";
import { Card } from "@/ui/card";
import { Skeleton } from "@/ui/skeleton";
import ApiKeyLoadError from "@/shared/ApiKeyLoadError/ApiKeyLoadError";
import ApiKeyCopyButton from "@/shared/ApiKeyCopyButton/ApiKeyCopyButton";
import TimelineStep from "@/shared/TimelineStep/TimelineStep";
import { OpikEvent } from "@/lib/analytics/tracking";
import InstallWithAITab from "@/v2/pages-shared/onboarding/InstallWithAITab";
import { useTrackOnboardingEvent } from "@/v2/pages-shared/onboarding/useOnboardingFlow";
import FirstTraceExampleDialog from "./components/FirstTraceExampleDialog";
import SetupCommand from "./components/SetupCommand";

const LOCATION = "first-trace";

const IntegrationFirstTrace: React.FC = () => {
  const trackOnboardingEvent = useTrackOnboardingEvent();
  const workspaceName = useActiveWorkspaceName();
  const hasApiKeys = useHasApiKeys();
  const { isLoading, isError, retry } = useUserApiKeyState();

  return (
    <Card className="mb-6 px-6 pt-5">
      <div className="grid grid-cols-1 gap-8 lg:grid-cols-2">
        <div className="min-w-0">
          <h2 className="comet-body-accented mb-4">Set up in your terminal</h2>
          <TimelineStep number={1}>
            <div className="flex flex-col gap-2.5">
              <h3 className="comet-body-s-accented">Connect to Opik</h3>
              <SetupCommand location={LOCATION} isLocal={!hasApiKeys} />
              <p className="comet-body-xs text-muted-slate">
                It can also add the Opik MCP server to your coding agent.
              </p>
            </div>
          </TimelineStep>
          {hasApiKeys && (
            <TimelineStep number={2}>
              <div className="flex flex-col items-start gap-2.5">
                <h3 className="comet-body-s-accented">
                  Paste your API key when it asks, then choose the workspace{" "}
                  <code className="inline-block font-code [overflow-wrap:anywhere]">
                    {workspaceName}
                  </code>
                </h3>
                {isLoading && <Skeleton className="h-8 w-32" />}
                {isError && <ApiKeyLoadError retry={retry} />}
                <ApiKeyCopyButton
                  id={`copy-api-key-button-${LOCATION}`}
                  onCopy={() =>
                    trackOnboardingEvent(OpikEvent.ONBOARDING_API_KEY_COPIED, {
                      location: LOCATION,
                    })
                  }
                />
              </div>
            </TimelineStep>
          )}
          <TimelineStep number={hasApiKeys ? 3 : 2} isLast>
            <div className="flex flex-col items-start gap-2.5">
              <h3 className="comet-body-s-accented">
                Choose your tool below and add Opik to your code
              </h3>
              <FirstTraceExampleDialog />
            </div>
          </TimelineStep>
        </div>
        <div className="min-w-0">
          <h2 className="comet-body-accented mb-4">Set up with AI</h2>
          <InstallWithAITab traceReceived={false} showTraceStep={false} />
        </div>
      </div>
    </Card>
  );
};

export default IntegrationFirstTrace;

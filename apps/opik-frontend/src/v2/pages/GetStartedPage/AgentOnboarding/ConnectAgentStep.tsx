import React, { useEffect, useMemo, useState } from "react";
import useLocalStorageState from "use-local-storage-state";
import { ArrowLeft, ArrowRight, BookOpen, Undo2 } from "lucide-react";
import { Button } from "@/ui/button";
import { useIsFeatureEnabled } from "@/contexts/feature-toggles-provider";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import { Tabs, TabsList, TabsTrigger, TabsContent } from "@/ui/tabs";
import Slack from "@/icons/slack.svg?react";
import usePluginsStore from "@/store/PluginsStore";
import { OpikEvent } from "@/lib/analytics/tracking";
import {
  useAgentOnboarding,
  AGENT_ONBOARDING_STEPS,
} from "./AgentOnboardingContext";
import {
  OPIK_SKILLS_ONBOARDING_FLOW,
  useOnboardingFlow,
  useTrackOnboardingEvent,
} from "@/v2/pages-shared/onboarding/useOnboardingFlow";
import useAgentSetupProgress from "./useAgentSetupProgress";
import AgentOnboardingCard from "./AgentOnboardingCard";
import InstallWithAITab from "@/v2/pages-shared/onboarding/InstallWithAITab";
import ManualIntegrationList from "./ManualIntegrationList";
import ManualIntegrationDetail from "./ManualIntegrationDetail";
import ShowDemoProjectButton from "./ShowDemoProjectButton";
import CopyApiKeyButton from "./CopyApiKeyButton";
import { INTEGRATIONS } from "@/constants/integrations";
import { SLACK_LINK } from "@/v2/pages-shared/onboarding/IntegrationExplorer/components/HelpLinks";

const FIRST_TRACE_TRACKED_KEY = "agent-onboarding-first-trace-tracked";

const ConnectAgentStep: React.FC = () => {
  const { goToStep, agentName } = useAgentOnboarding();
  const InviteDevButton = usePluginsStore((state) => state.InviteDevButton);
  const demoDataEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.DEMO_DATA_ENABLED,
  );

  const aiAssistedUsesOpikSkills =
    useOnboardingFlow() === OPIK_SKILLS_ONBOARDING_FLOW;
  const trackOnboardingEvent = useTrackOnboardingEvent();

  const [activeTab, setActiveTab] = useState("install-with-ai");

  const [manualCategory, setManualCategory] = useState<string | null>(null);
  const [selectedIntegrationId, setSelectedIntegrationId] = useState<
    string | null
  >(null);

  const [promptSent, setPromptSent] = useState(false);
  const { firstTraceId, traceReceived, progress } = useAgentSetupProgress({
    agentName,
    promptSent,
    trackProgress: aiAssistedUsesOpikSkills,
  });

  const [trackedTraceId, setTrackedTraceId] = useLocalStorageState<
    string | null
  >(FIRST_TRACE_TRACKED_KEY, { defaultValue: null });

  useEffect(() => {
    if (firstTraceId && firstTraceId !== trackedTraceId) {
      trackOnboardingEvent(OpikEvent.ONBOARDING_FIRST_TRACE_RECEIVED, {
        agent_name: agentName,
        trace_id: firstTraceId,
      });
      setTrackedTraceId(firstTraceId);
    }
  }, [
    firstTraceId,
    trackedTraceId,
    agentName,
    setTrackedTraceId,
    trackOnboardingEvent,
  ]);

  const handleViewTraces = () => {
    trackOnboardingEvent(OpikEvent.ONBOARDING_EXPLORE_CLICKED, {
      trace_received: traceReceived,
    });
    goToStep(AGENT_ONBOARDING_STEPS.DONE, {
      agentName,
      traceId: firstTraceId,
    });
  };

  const handleBack = () => {
    trackOnboardingEvent(OpikEvent.ONBOARDING_BACK_CLICKED);
    goToStep(AGENT_ONBOARDING_STEPS.AGENT_NAME, { agentName });
  };

  const selectedIntegration = selectedIntegrationId
    ? INTEGRATIONS.find((i) => i.id === selectedIntegrationId)
    : undefined;

  const handleTabChange = (value: string) => {
    trackOnboardingEvent(OpikEvent.ONBOARDING_TAB_CHANGED, { tab: value });
    setActiveTab(value);
    setSelectedIntegrationId(null);
  };

  const tabs = useMemo(
    () => [
      {
        value: "install-with-ai",
        label: "AI-assisted setup",
        content: (
          <InstallWithAITab
            traceReceived={traceReceived}
            agentName={agentName}
            progress={aiAssistedUsesOpikSkills ? progress : undefined}
            onPromptAction={() => setPromptSent(true)}
          />
        ),
      },
      {
        value: "manual-integration",
        label: "Manual setup",
        content: (
          <ManualIntegrationList
            onSelectIntegration={setSelectedIntegrationId}
            activeCategory={manualCategory}
            onCategoryChange={setManualCategory}
          />
        ),
      },
    ],
    [
      traceReceived,
      manualCategory,
      agentName,
      aiAssistedUsesOpikSkills,
      progress,
    ],
  );

  if (selectedIntegration) {
    return (
      <AgentOnboardingCard
        title=""
        headerContent={
          <div className="flex items-center justify-between gap-4">
            <Button
              variant="outline"
              size="xs"
              onClick={() => setSelectedIntegrationId(null)}
              className="w-fit"
              id="onboarding-integration-back"
              data-fs-element="OnboardingIntegrationBack"
            >
              <Undo2 className="mr-1 size-3" />
              Back to integrations
            </Button>
            <CopyApiKeyButton location="integration" />
          </div>
        }
        showFooterSeparator
        footer={
          <div className="flex w-full flex-col gap-3">
            <div className="flex flex-col gap-1">
              <span className="comet-body-xs-accented">Need some help?</span>
              <span className="comet-body-xs text-muted-slate">
                Get help from your team or ours. Choose the option that works
                best for you.
              </span>
            </div>
            <div className="flex gap-2.5">
              {InviteDevButton && <InviteDevButton size="2xs" />}
              <Button
                variant="outline"
                size="2xs"
                className="flex-1"
                asChild
                id="onboarding-slack"
                data-fs-element="OnboardingSlack"
              >
                <a href={SLACK_LINK} target="_blank" rel="noopener noreferrer">
                  <Slack className="mr-1.5 size-3" />
                  Get help in Slack
                </a>
              </Button>
              <Button
                variant="outline"
                size="2xs"
                className="flex-1"
                asChild
                id="onboarding-integration-docs"
                data-fs-element="OnboardingIntegrationDocs"
              >
                <a
                  href={selectedIntegration.docsLink}
                  target="_blank"
                  rel="noopener noreferrer"
                >
                  <BookOpen className="mr-1.5 size-3" />
                  Read the docs
                </a>
              </Button>
            </div>
          </div>
        }
      >
        <ManualIntegrationDetail integration={selectedIntegration} />
      </AgentOnboardingCard>
    );
  }

  return (
    <AgentOnboardingCard
      title={`Set up Opik for ${agentName}`}
      description="Let your coding agent add tracing, or set it up yourself."
      headerAction={<CopyApiKeyButton location="header" />}
      showFooterSeparator
      footer={
        <>
          <Button
            variant="outline"
            className="mr-auto gap-1.5"
            onClick={handleBack}
            id="onboarding-step2-back"
            data-fs-element="onboarding-step2-back"
          >
            <ArrowLeft className="size-3.5" />
            Back
          </Button>
          {traceReceived || !demoDataEnabled ? (
            <Button
              onClick={handleViewTraces}
              id="onboarding-step2-view-traces"
              data-fs-element="onboarding-step2-view-traces"
            >
              Explore Opik
              <ArrowRight className="size-3.5" />
            </Button>
          ) : (
            <ShowDemoProjectButton />
          )}
        </>
      }
    >
      <Tabs value={activeTab} onValueChange={handleTabChange}>
        <TabsList variant="underline">
          {tabs.map((tab) => (
            <TabsTrigger key={tab.value} value={tab.value} variant="underline">
              {tab.label}
            </TabsTrigger>
          ))}
        </TabsList>

        {tabs.map((tab) => (
          <TabsContent key={tab.value} value={tab.value}>
            {tab.content}
          </TabsContent>
        ))}
      </Tabs>
    </AgentOnboardingCard>
  );
};

export default ConnectAgentStep;

import React, {
  createContext,
  useContext,
  useCallback,
  useEffect,
  useState,
} from "react";
import useLocalStorageState from "use-local-storage-state";
import posthog from "posthog-js";
import { useFeatureFlagVariantKey } from "posthog-js/react";
import useSubmitOnboardingAnswerMutation from "@/api/feedback/useSubmitOnboardingAnswerMutation";
import { useActiveWorkspaceName } from "@/store/AppStore";
import { OpikEventName, trackEvent } from "@/lib/analytics/tracking";

export const AGENT_ONBOARDING_KEY = "agent-onboarding";
export const MANUAL_ONBOARDING_KEY = "manual-onboarding";

export const AI_ASSISTED_OPIK_SKILLS_FEATURE_FLAG_KEY =
  "onboarding-integrations-3-options";

export const DEFAULT_ONBOARDING_FLOW = "manual";

export const OPIK_SKILLS_ONBOARDING_FLOW = "control";

export const useOnboardingFlow = () =>
  useFeatureFlagVariantKey(AI_ASSISTED_OPIK_SKILLS_FEATURE_FLAG_KEY) ??
  DEFAULT_ONBOARDING_FLOW;

export const useTrackOnboardingEvent = () => {
  const flow = useOnboardingFlow();
  return useCallback(
    (event: OpikEventName, properties?: Record<string, unknown>) =>
      trackEvent(event, { ...properties, flow }),
    [flow],
  );
};

// Guided mobile onboarding A/B test (OPIK-7476 / PostHog experiment 387337).
// On phones, "test" (Group B) gets the guided MobileOnboarding flow that steers
// users to activate on desktop (no Run button); "control" (Group A) keeps the
// legacy onboarding flow with the Run button. Undefined (PostHog unavailable or
// flag not yet resolved) falls back to "control" at every call site.
export const GUIDED_MOBILE_ONBOARDING_FLOW_FEATURE_FLAG_KEY =
  "guided-mobile-onboarding-flow";

export const GUIDED_MOBILE_ONBOARDING_VARIANTS = {
  CONTROL: "control",
  TEST: "test",
} as const;

export const TRACES_OLDEST_FIRST_SORTING = [{ id: "id", desc: false }];

export const AGENT_ONBOARDING_STEPS = {
  AGENT_NAME: "agent-name",
  CONNECT_AGENT: "connect-agent",
  DEMO_LOADING: "demo-loading",
  DONE: "done",
} as const;

export type AgentOnboardingStep =
  | null
  | (typeof AGENT_ONBOARDING_STEPS)[keyof typeof AGENT_ONBOARDING_STEPS];

const KNOWN_STEPS: AgentOnboardingStep[] = Object.values(
  AGENT_ONBOARDING_STEPS,
);

export interface AgentOnboardingState {
  step: AgentOnboardingStep;
  agentName: string;
  traceId?: string;
}

interface AgentOnboardingContextValue {
  currentStep: AgentOnboardingStep;
  agentName: string;
  goToStep: (
    nextStep: AgentOnboardingStep,
    data: Omit<AgentOnboardingState, "step">,
  ) => void;
}

const AgentOnboardingContext =
  createContext<AgentOnboardingContextValue | null>(null);

export const useAgentOnboarding = () => {
  const context = useContext(AgentOnboardingContext);
  if (!context) {
    throw new Error(
      "useAgentOnboarding must be used within AgentOnboardingProvider",
    );
  }
  return context;
};

const DEFAULT_STATE: AgentOnboardingState = {
  step: AGENT_ONBOARDING_STEPS.AGENT_NAME,
  agentName: "",
};

interface AgentOnboardingProviderProps {
  children: React.ReactNode;
}

const AgentOnboardingProvider: React.FC<AgentOnboardingProviderProps> = ({
  children,
}) => {
  const workspaceName = useActiveWorkspaceName();
  const [persistedState, setPersistedState] =
    useLocalStorageState<AgentOnboardingState>(
      `${AGENT_ONBOARDING_KEY}-${workspaceName}`,
      { defaultValue: DEFAULT_STATE },
    );
  const [transientStep, setTransientStep] =
    useState<AgentOnboardingStep | null>(null);

  const persistedStep = KNOWN_STEPS.includes(persistedState.step)
    ? persistedState.step
    : AGENT_ONBOARDING_STEPS.AGENT_NAME;
  const currentStep = transientStep ?? persistedStep;

  const submitAnswer = useSubmitOnboardingAnswerMutation();

  useEffect(() => {
    if (
      currentStep === AGENT_ONBOARDING_STEPS.DONE ||
      currentStep === AGENT_ONBOARDING_STEPS.DEMO_LOADING
    )
      return;

    const hash = `#${currentStep}`;
    const traceParam = new URLSearchParams(window.location.search).get("trace");

    if (window.location.hash !== hash && !traceParam) {
      window.history.replaceState(null, "", hash);

      try {
        if (posthog.is_capturing()) {
          posthog.capture("$pageview");
        }
      } catch {
        // PostHog may not be initialized
      }
    }
  }, [currentStep]);

  const goToStep = useCallback(
    (
      nextStep: AgentOnboardingStep,
      data: Omit<AgentOnboardingState, "step">,
    ) => {
      const stepKey =
        currentStep && currentStep !== AGENT_ONBOARDING_STEPS.DONE
          ? currentStep
          : "unknown";

      if (nextStep !== AGENT_ONBOARDING_STEPS.AGENT_NAME) {
        submitAnswer.mutate({ answer: data.agentName, step: stepKey });
      }

      if (nextStep === AGENT_ONBOARDING_STEPS.DEMO_LOADING) {
        setTransientStep(nextStep);
        setPersistedState((prev) => ({ ...prev, ...data }));
      } else {
        setTransientStep(null);
        setPersistedState({ ...data, step: nextStep });
      }
    },
    [currentStep, submitAnswer, setPersistedState],
  );

  if (currentStep === AGENT_ONBOARDING_STEPS.DONE) {
    return null;
  }

  return (
    <AgentOnboardingContext.Provider
      value={{
        currentStep,
        agentName: persistedState.agentName,
        goToStep,
      }}
    >
      {children}
    </AgentOnboardingContext.Provider>
  );
};

export default AgentOnboardingProvider;

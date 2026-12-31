import React from "react";

import {
  Dialog,
  DialogContent,
  DialogHeader,
  DialogTitle,
  DialogAutoScrollBody,
} from "@/ui/dialog";
import { Separator } from "@/ui/separator";
import CodeHighlighter from "@/shared/CodeHighlighter/CodeHighlighter";
import {
  INSTALL_OPIK_DEFAULT_DESCRIPTION,
  INSTALL_OPIK_DEFAULT_TITLE,
} from "@/constants/shared";
import useAppStore from "@/store/AppStore";
import { useUserApiKeyState } from "@/api/auth/useUserApiKey";
import { Skeleton } from "@/ui/skeleton";
import ApiKeyLoadError from "@/shared/ApiKeyLoadError/ApiKeyLoadError";
import { useActiveProjectNameQuery } from "@/hooks/useActiveProjectName";
import { putConfigInCode } from "@/lib/formatCodeSnippets";
import { Integration } from "@/constants/integrations";
import HelpLinks from "./HelpLinks";
import { ExternalLink } from "lucide-react";
import { IntegrationStep } from "./IntegrationStep";
import AdditionalIntegrationSteps from "@/shared/OnboardingIntegrationsPage/AdditionalIntegrationSteps";
import { useFeatureFlagVariantKey } from "posthog-js/react";
import CodeExecutor from "@/v2/pages-shared/onboarding/CodeExecutor/CodeExecutor";
import CopyCodeButton from "@/v2/pages-shared/onboarding/CopyCodeButton";
import OpenPromptButton from "@/v2/pages-shared/onboarding/OpenPromptButton";
import { buildInstrumentPrompt } from "@/v2/pages-shared/onboarding/helpers";
import { useTrackOnboardingEvent } from "@/v2/pages-shared/onboarding/useOnboardingFlow";
import ApiKeyCopyButton from "@/shared/ApiKeyCopyButton/ApiKeyCopyButton";
import { OpikEvent } from "@/lib/analytics/tracking";
import { useTheme } from "@/contexts/theme-provider";
import { THEME_MODE } from "@/constants/theme";
import { usePermissions } from "@/contexts/PermissionsContext";
import { useIsPhone } from "@/hooks/useIsPhone";
import useHasApiKeys from "@/hooks/useHasApiKeys";
import {
  GUIDED_MOBILE_ONBOARDING_FLOW_FEATURE_FLAG_KEY,
  GUIDED_MOBILE_ONBOARDING_VARIANTS,
} from "@/v2/pages/GetStartedPage/AgentOnboarding/AgentOnboardingContext";

type IntegrationDetailsDialogProps = {
  selectedIntegration?: Integration;
  onClose: () => void;
  // Keeps the help links in view while the steps scroll.
  pinHelp?: boolean;
};

const IntegrationDetailsDialog: React.FunctionComponent<
  IntegrationDetailsDialogProps
> = ({ selectedIntegration, onClose, pinHelp = false }) => {
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  // Loaded only while an integration is open; the agent prompt waits for it.
  const {
    apiKey,
    isLoading: isApiKeyLoading,
    isError: isApiKeyError,
    retry: retryApiKey,
  } = useUserApiKeyState({ enabled: Boolean(selectedIntegration) });
  const variant = useFeatureFlagVariantKey("run-button-activation-test");
  // Group A (control) of the guided-mobile-onboarding A/B test (OPIK-7476) is
  // defined as the legacy onboarding flow *with* the Run button, so force the
  // code executor on for those phone users regardless of the separate
  // run-button-activation-test rollout.
  const { isPhone } = useIsPhone();
  const guidedMobileOnboardingVariant =
    useFeatureFlagVariantKey(GUIDED_MOBILE_ONBOARDING_FLOW_FEATURE_FLAG_KEY) ??
    GUIDED_MOBILE_ONBOARDING_VARIANTS.CONTROL;
  const isGuidedMobileOnboardingControl =
    isPhone &&
    guidedMobileOnboardingVariant === GUIDED_MOBILE_ONBOARDING_VARIANTS.CONTROL;
  const { projectName, isLoading: isProjectNameLoading } =
    useActiveProjectNameQuery();
  const { themeMode } = useTheme();
  const hasApiKeys = useHasApiKeys();
  const trackOnboardingEvent = useTrackOnboardingEvent();
  const {
    permissions: { canLogTraceSpanThread },
  } = usePermissions();

  if (!selectedIntegration) {
    return null;
  }

  const iconSrc =
    themeMode === THEME_MODE.DARK && selectedIntegration.whiteIcon
      ? selectedIntegration.whiteIcon
      : selectedIntegration.icon;

  const { code: codeWithConfig, lines } = putConfigInCode({
    code: selectedIntegration.code,
    workspaceName,
    apiKey,
    shouldMaskApiKey: true,
    withHighlight: true,
    projectName,
  });

  const { exampleRun, localInstallCommand } = selectedIntegration;
  const installCommand =
    !hasApiKeys && localInstallCommand
      ? localInstallCommand
      : selectedIntegration.installCommand;
  const canShowCodeExecutor =
    Boolean(apiKey) &&
    canLogTraceSpanThread &&
    (variant === "test" || isGuidedMobileOnboardingControl);

  const handleOpenChange = (newOpen: boolean) => {
    if (!newOpen) {
      onClose();
    }
  };

  const helpLinks = (
    <HelpLinks
      onCloseParentDialog={onClose}
      title="Need some help?"
      description="Get help from your team or ours. Choose the option that works best for you."
      compact={pinHelp}
    >
      <HelpLinks.InviteDev />
      <HelpLinks.Slack />
      <HelpLinks.WatchTutorial />
    </HelpLinks>
  );

  return (
    <Dialog open={!!selectedIntegration} onOpenChange={handleOpenChange}>
      <DialogContent className="max-w-[920px] gap-2">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-1.5">
            <img
              alt={selectedIntegration.title}
              src={iconSrc}
              className="size-7 shrink-0"
            />
            {selectedIntegration.title} Integration
          </DialogTitle>
        </DialogHeader>

        <DialogAutoScrollBody className="border-0">
          <div className="comet-body-s mb-6 text-muted-slate">
            It all starts with a trace. Follow these quick steps to log your
            first set of LLM calls so you can use Opik to analyze them and
            improve performance.{" "}
            <a
              href={selectedIntegration.docsLink}
              target="_blank"
              rel="noopener noreferrer"
              className="inline-flex items-center gap-1 text-primary hover:underline dark:text-primary-hover"
            >
              Read full guide
              <ExternalLink className="size-3" />
            </a>{" "}
            in our docs.
          </div>

          {selectedIntegration.code && (
            <IntegrationStep
              title="Set up with your coding agent"
              className="mb-6"
            >
              {isApiKeyLoading ? (
                <Skeleton className="h-6 w-36" />
              ) : isApiKeyError ? (
                <ApiKeyLoadError retry={retryApiKey} />
              ) : (
                <OpenPromptButton
                  prompt={buildInstrumentPrompt({
                    workspaceName,
                    projectName,
                    apiKey,
                  })}
                  integration={selectedIntegration.id}
                />
              )}
            </IntegrationStep>
          )}
          <IntegrationStep
            title={
              selectedIntegration.installTitle ?? INSTALL_OPIK_DEFAULT_TITLE
            }
            description={
              selectedIntegration.installDescription ??
              INSTALL_OPIK_DEFAULT_DESCRIPTION
            }
            className="mb-6"
          >
            <div className="min-h-7">
              <CodeHighlighter
                data={installCommand}
                onCopy={() =>
                  trackOnboardingEvent(OpikEvent.ONBOARDING_INSTALL_COPIED, {
                    integration: selectedIntegration.id,
                  })
                }
              />
            </div>
          </IntegrationStep>
          {selectedIntegration.additionalSteps && (
            <AdditionalIntegrationSteps
              steps={selectedIntegration.additionalSteps}
              workspaceName={workspaceName}
              apiKey={apiKey}
              projectName={projectName}
              IntegrationStep={IntegrationStep}
              stepClassName="mb-6"
            />
          )}
          {/* On failure, the notice in the first step covers this one too. */}
          {selectedIntegration.code && !isApiKeyError && (
            <IntegrationStep
              title={`2. Run the following code to get started with ${selectedIntegration.title}`}
              className="mb-6"
            >
              {isApiKeyLoading ? (
                <Skeleton className="h-64 w-full" />
              ) : (
                <>
                  <div className="mb-3 flex flex-wrap items-center gap-2">
                    <CopyCodeButton
                      code={codeWithConfig}
                      integration={selectedIntegration.id}
                    />
                    <ApiKeyCopyButton
                      id="copy-api-key-button-integration"
                      size="xs"
                      onCopy={() =>
                        trackOnboardingEvent(
                          OpikEvent.ONBOARDING_API_KEY_COPIED,
                          {
                            location: "integration-dialog",
                            integration: selectedIntegration.id,
                          },
                        )
                      }
                    />
                  </div>
                  {exampleRun && canShowCodeExecutor ? (
                    <CodeExecutor
                      exampleRun={exampleRun}
                      data={codeWithConfig}
                      workspaceName={workspaceName}
                      projectName={projectName}
                      isProjectNameLoading={isProjectNameLoading}
                      highlightedLines={lines}
                    />
                  ) : (
                    <CodeHighlighter
                      data={codeWithConfig}
                      highlightedLines={lines}
                      language={selectedIntegration.codeLanguage}
                      hideCopy
                    />
                  )}
                </>
              )}
            </IntegrationStep>
          )}

          {!pinHelp && (
            <>
              <Separator className="my-6" />
              {helpLinks}
            </>
          )}
        </DialogAutoScrollBody>
        {pinHelp && <div className="border-t pt-4">{helpLinks}</div>}
      </DialogContent>
    </Dialog>
  );
};

export default IntegrationDetailsDialog;

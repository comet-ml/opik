import React, { useEffect } from "react";
import AIProvidersTab from "@/v2/pages/ConfigurationPage/AIProvidersTab/AIProvidersTab";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/ui/tabs";
import { StringParam, useQueryParam } from "use-query-params";
import usePluginsStore from "@/store/PluginsStore";
import FeedbackDefinitionsTab from "@/v2/pages/ConfigurationPage/FeedbackDefinitionsTab/FeedbackDefinitionsTab";
import EnvironmentsTab from "@/v2/pages/ConfigurationPage/EnvironmentsTab/EnvironmentsTab";
import WorkspacePreferencesTab from "./WorkspacePreferencesTab/WorkspacePreferencesTab";
import CostCenterTab from "./CostCenterTab/CostCenterTab";
import { CONFIGURATION_TABS } from "@/v2/constants/configuration";
import { useIsFeatureEnabled } from "@/contexts/feature-toggles-provider";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import { Tag } from "@/ui/tag";
import { OpikEvent, trackEvent } from "@/lib/analytics/tracking";

const DEFAULT_TAB = CONFIGURATION_TABS.FEEDBACK_DEFINITIONS;

const ConfigurationPage = () => {
  const [tab, setTab] = useQueryParam("tab", StringParam);

  const CollaboratorsTabTrigger = usePluginsStore(
    (state) => state.CollaboratorsTabTrigger,
  );
  const CollaboratorsTab = usePluginsStore((state) => state.CollaboratorsTab);
  const CostCenterTabTrigger = usePluginsStore(
    (state) => state.CostCenterTabTrigger,
  );
  // Only the Comet plugin installs the Members tab. Inside Comet, prices are set on EM's admin page, so this tab is
  // for self-hosted Opik only.
  const isInsideComet = Boolean(CollaboratorsTab);
  const isModelPricesEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.MODEL_PRICES_ENABLED,
  );
  const isCostCenterShown = isModelPricesEnabled && !isInsideComet;
  const isCostCenterLinkShown = isModelPricesEnabled && isInsideComet;

  useEffect(() => {
    if (!tab) {
      setTab(DEFAULT_TAB, "replaceIn");
    }
  }, [tab, setTab]);

  // Fall back at render time instead of rewriting the URL: toggles read false until they load, so a redirect would
  // drop a valid ?tab=cost-center link on every page load.
  const visibleTab =
    tab === CONFIGURATION_TABS.COST_CENTER && !isCostCenterShown
      ? DEFAULT_TAB
      : tab;

  return (
    <div className="pt-5">
      <h1 className="comet-body-accented">Configuration</h1>

      <div className="mt-6">
        <Tabs value={visibleTab ?? DEFAULT_TAB} onValueChange={setTab}>
          <TabsList variant="underline">
            <TabsTrigger
              variant="underline"
              value={CONFIGURATION_TABS.FEEDBACK_DEFINITIONS}
            >
              Feedback definitions
            </TabsTrigger>
            <TabsTrigger
              variant="underline"
              value={CONFIGURATION_TABS.ENVIRONMENTS}
            >
              Environments
            </TabsTrigger>
            <TabsTrigger
              variant="underline"
              value={CONFIGURATION_TABS.AI_PROVIDER}
            >
              AI Providers
            </TabsTrigger>
            {isCostCenterShown && (
              <TabsTrigger
                variant="underline"
                value={CONFIGURATION_TABS.COST_CENTER}
                className="gap-1.5"
              >
                Cost center
                <Tag size="sm" variant="gray">
                  Organization
                </Tag>
              </TabsTrigger>
            )}
            {isCostCenterLinkShown && CostCenterTabTrigger && (
              <CostCenterTabTrigger
                onClick={() =>
                  trackEvent(OpikEvent.COST_CENTER_LINK_CLICKED, {
                    source: "configuration",
                    target: "em",
                  })
                }
              />
            )}
            <TabsTrigger
              variant="underline"
              value={CONFIGURATION_TABS.WORKSPACE_PREFERENCES}
            >
              Workspace preferences
            </TabsTrigger>
            {CollaboratorsTabTrigger && CollaboratorsTab && (
              <CollaboratorsTabTrigger value={CONFIGURATION_TABS.MEMBERS} />
            )}
          </TabsList>

          <TabsContent value={CONFIGURATION_TABS.FEEDBACK_DEFINITIONS}>
            <FeedbackDefinitionsTab />
          </TabsContent>

          <TabsContent value={CONFIGURATION_TABS.ENVIRONMENTS}>
            <EnvironmentsTab />
          </TabsContent>

          <TabsContent value={CONFIGURATION_TABS.AI_PROVIDER}>
            <AIProvidersTab />
          </TabsContent>

          {isCostCenterShown && (
            <TabsContent value={CONFIGURATION_TABS.COST_CENTER}>
              <CostCenterTab />
            </TabsContent>
          )}

          <TabsContent value={CONFIGURATION_TABS.WORKSPACE_PREFERENCES}>
            <WorkspacePreferencesTab />
          </TabsContent>

          {CollaboratorsTabTrigger && CollaboratorsTab && (
            <TabsContent value={CONFIGURATION_TABS.MEMBERS}>
              <CollaboratorsTab />
            </TabsContent>
          )}
        </Tabs>
      </div>
    </div>
  );
};

export default ConfigurationPage;

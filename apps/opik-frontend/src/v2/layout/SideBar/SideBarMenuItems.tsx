import React from "react";
import { useActiveProjectId } from "@/store/AppStore";
import usePluginsStore from "@/store/PluginsStore";
import { Separator } from "@/ui/separator";
import SidebarMenuItem, {
  MenuItem,
} from "@/v2/layout/SideBar/MenuItem/SidebarMenuItem";
import getMenuItems from "@/v2/layout/SideBar/helpers/getMenuItems";
import { usePermissions } from "@/contexts/PermissionsContext";
import { useIsFeatureEnabled } from "@/contexts/feature-toggles-provider";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import { cn } from "@/lib/utils";

interface SideBarMenuItemsProps {
  expanded: boolean;
}

const SideBarMenuItems: React.FC<SideBarMenuItemsProps> = ({ expanded }) => {
  const activeProjectId = useActiveProjectId();
  const AssistantSidebar = usePluginsStore((state) => state.AssistantSidebar);
  const ollieEnabled = useIsFeatureEnabled(FeatureToggleKeys.OLLIE_ENABLED);
  const agentInsightsEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.AGENT_INSIGHTS_ENABLED,
  );
  const projectHomepageEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.PROJECT_HOMEPAGE_ENABLED,
  );
  const topicsEnabled = useIsFeatureEnabled(FeatureToggleKeys.TOPICS_ENABLED);
  const {
    permissions: {
      canViewExperiments,
      canViewDatasets,
      canViewDashboards,
      canViewPrompts,
      canUsePlayground,
      canViewAgentPlayground,
      canViewOptimizationRuns,
      canViewOnlineEvaluationRules,
      canViewAlerts,
    },
  } = usePermissions();

  const menuItems = getMenuItems({
    projectId: activeProjectId,
    canViewExperiments,
    canViewDatasets,
    canViewDashboards,
    canViewPrompts,
    canUsePlayground,
    canViewAgentPlayground,
    canViewOptimizationRuns,
    canViewOnlineEvaluationRules,
    canViewAlerts,
    showHomePage: projectHomepageEnabled,
    showOlliePage: !!AssistantSidebar && ollieEnabled,
    showDiagnostics: !!AssistantSidebar && ollieEnabled && agentInsightsEnabled,
    showTopics: topicsEnabled,
  });

  const renderItems = (items: MenuItem[]) => {
    return items.map((item) => (
      <SidebarMenuItem key={item.id} item={item} expanded={expanded} />
    ));
  };

  return (
    <>
      {menuItems.map((menuGroup, index) => (
        <li key={menuGroup.id} className={expanded ? "pb-3" : "pb-1"}>
          {menuGroup.label &&
            (expanded ? (
              <div className="comet-body-xs-accented truncate px-2 py-1 text-light-slate">
                {menuGroup.label}
              </div>
            ) : (
              <div className="py-1">
                {index > 0 && <Separator className="mx-1 w-auto" />}
              </div>
            ))}
          <ul
            className={cn(
              "flex flex-col text-foreground",
              !expanded && "gap-1",
            )}
          >
            {renderItems(menuGroup.items)}
          </ul>
        </li>
      ))}
    </>
  );
};

export default SideBarMenuItems;

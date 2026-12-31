import React, { useEffect, useMemo } from "react";
import { AxiosError } from "axios";
import { Link, Navigate, useParams } from "@tanstack/react-router";
import { StringParam, useQueryParam } from "use-query-params";

import useFeatureToggle from "@/api/feature-toggle/useFeatureToggle";
import useRuleById from "@/api/automations/useRuleById";
import { usePermissions } from "@/contexts/PermissionsContext";
import { generateRuleTracesFilter } from "@/lib/filters";
import BackButton from "@/shared/BackButton/BackButton";
import NoData from "@/shared/NoData/NoData";
import PageBodyStickyContainer from "@/shared/PageBodyStickyContainer/PageBodyStickyContainer";
import { useActiveWorkspaceName } from "@/store/AppStore";
import useBreadcrumbsStore from "@/store/BreadcrumbsStore";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import { LOGS_SOURCE } from "@/types/traces";
import { Button } from "@/ui/button";
import { Skeleton } from "@/ui/skeleton";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/ui/tabs";
import { useRedirectToOwnProject } from "@/v2/hooks/useRedirectToOwnProject";
import PageBodyScrollContainer from "@/v2/layout/PageBodyScrollContainer/PageBodyScrollContainer";
import { EVALUATION_TRACES_VIEW_CONFIG } from "@/v2/pages-shared/automations/EvaluationTracesSidebar";
import RuleLogs from "@/v2/pages-shared/automations/RuleLogs";
import TraceLogsView from "@/v2/pages-shared/traces/TraceLogsView/TraceLogsView";
import RuleConfigTab from "@/v2/pages/OnlineEvaluationRulePage/RuleConfigTab/RuleConfigTab";
import RuleEnabledSwitch from "@/v2/pages/OnlineEvaluationRulePage/RuleEnabledSwitch";

const LIST_ROUTE = "/$workspaceName/projects/$projectId/online-evaluation";

enum RULE_TAB {
  config = "config",
  traces = "traces",
  logs = "logs",
}

const RULE_TAB_LABELS: Record<RULE_TAB, string> = {
  [RULE_TAB.config]: "Config",
  [RULE_TAB.traces]: "Traces",
  [RULE_TAB.logs]: "Execution logs",
};

const RULE_TABS = Object.values(RULE_TAB);

const OnlineEvaluationRulePage: React.FC = () => {
  const { projectId, ruleId } = useParams({ strict: false }) as {
    projectId: string;
    ruleId: string;
  };
  const workspaceName = useActiveWorkspaceName();
  const {
    permissions: { canUpdateOnlineEvaluationRules },
  } = usePermissions();
  const [tab, setTab] = useQueryParam("tab", StringParam, {
    updateType: "replaceIn",
  });
  const activeTab = RULE_TABS.find((value) => value === tab) ?? RULE_TAB.config;

  // The toggles from their query, not the provider: the provider reports the flag off until they load, which would
  // send every direct link back to the list.
  const { data: toggles, isPending: isTogglesPending } = useFeatureToggle({
    workspaceName,
  });
  const isOff =
    !isTogglesPending && !toggles?.[FeatureToggleKeys.JUDGE_ALIGNMENT_ENABLED];

  const {
    data: rule,
    error,
    refetch,
  } = useRuleById({ ruleId }, { enabled: !isTogglesPending && !isOff });

  const projects = rule?.projects ?? [];
  useRedirectToOwnProject(
    projects.some((project) => project.project_id === projectId)
      ? projectId
      : projects[0]?.project_id,
  );

  const ruleName = rule?.name;
  const setBreadcrumbParam = useBreadcrumbsStore((state) => state.setParam);
  useEffect(() => {
    if (ruleName) setBreadcrumbParam("ruleId", ruleId, ruleName);
  }, [ruleId, ruleName, setBreadcrumbParam]);

  const tracesFilters = useMemo(
    () => generateRuleTracesFilter(ruleId),
    [ruleId],
  );

  if (isOff) {
    return (
      <Navigate to={LIST_ROUTE} params={{ workspaceName, projectId }} replace />
    );
  }

  const renderContent = () => {
    if (rule) {
      return (
        <Tabs
          value={activeTab}
          onValueChange={setTab}
          className="min-w-min"
          key={ruleId}
        >
          <PageBodyStickyContainer direction="horizontal" limitWidth>
            <TabsList variant="segmented-primary">
              {RULE_TABS.map((value) => (
                <TabsTrigger
                  key={value}
                  variant="segmented-primary"
                  size="sm"
                  value={value}
                >
                  {RULE_TAB_LABELS[value]}
                </TabsTrigger>
              ))}
            </TabsList>
          </PageBodyStickyContainer>
          <TabsContent value={RULE_TAB.config}>
            <PageBodyStickyContainer
              className="pb-6"
              direction="horizontal"
              limitWidth
            >
              <RuleConfigTab
                rule={rule}
                projectId={projectId}
                canEdit={canUpdateOnlineEvaluationRules}
              />
            </PageBodyStickyContainer>
          </TabsContent>
          <TabsContent value={RULE_TAB.traces}>
            <TraceLogsView
              projectId={projectId}
              logsSource={LOGS_SOURCE.evaluator}
              viewConfig={EVALUATION_TRACES_VIEW_CONFIG}
              scopeFilters={tracesFilters}
              layout="page"
            />
          </TabsContent>
          <TabsContent value={RULE_TAB.logs}>
            <div className="-mt-4">
              <RuleLogs ruleId={ruleId} />
            </div>
          </TabsContent>
        </Tabs>
      );
    }

    if ((error as AxiosError | null)?.response?.status === 404) {
      return (
        <NoData
          icon={<div className="comet-title-m mb-1 text-foreground">404</div>}
          title="This online evaluation could not be found"
          message="The online evaluation you're looking for doesn't exist or has been deleted."
        >
          <div className="pt-5">
            <Link to={LIST_ROUTE} params={{ workspaceName, projectId }}>
              <Button>Back to online evaluation</Button>
            </Link>
          </div>
        </NoData>
      );
    }

    if (error) {
      return (
        <NoData
          title="Couldn't load online evaluation"
          message="Check your connection and try again."
        >
          <Button className="mt-5" onClick={() => refetch()}>
            Try again
          </Button>
        </NoData>
      );
    }

    return (
      <div className="flex flex-col gap-4 px-6" data-testid="rule-page-loading">
        <Skeleton className="h-8" />
        <Skeleton className="h-96" />
      </div>
    );
  };

  return (
    <PageBodyScrollContainer>
      <PageBodyStickyContainer
        className="flex min-h-8 items-center justify-between gap-4 py-3"
        direction="horizontal"
        limitWidth
      >
        <div className="flex min-w-0 items-center gap-2">
          <BackButton to={LIST_ROUTE} tooltip="Back to online evaluation" />
          <h1 className="comet-body-accented truncate break-words leading-5 text-foreground-secondary">
            {ruleName}
          </h1>
        </div>
        {rule && (
          <RuleEnabledSwitch
            rule={rule}
            canEdit={canUpdateOnlineEvaluationRules}
          />
        )}
      </PageBodyStickyContainer>
      {renderContent()}
    </PageBodyScrollContainer>
  );
};

export default OnlineEvaluationRulePage;

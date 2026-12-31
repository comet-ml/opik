import { useSearch } from "@tanstack/react-router";

import NoData from "@/shared/NoData/NoData";
import PageBodyScrollContainer from "@/v2/layout/PageBodyScrollContainer/PageBodyScrollContainer";
import RuleLogs from "@/v2/pages-shared/automations/RuleLogs";

const AutomationLogsPage = () => {
  const {
    rule_id,
    trace_id,
  }: {
    rule_id?: string;
    trace_id?: string;
  } = useSearch({ strict: false });

  if (!rule_id) {
    return <NoData message="No rule parameters set."></NoData>;
  }

  return (
    <div className="mx-6 flex h-full flex-col bg-soft-background">
      <PageBodyScrollContainer>
        <RuleLogs ruleId={rule_id} traceId={trace_id} title="Logs" />
      </PageBodyScrollContainer>
    </div>
  );
};

export default AutomationLogsPage;

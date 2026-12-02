import React, { useEffect } from "react";
import { StringParam, useQueryParam } from "use-query-params";

import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/ui/tabs";
import useGuardrailsFineTuningEnabled from "@/api/feature-toggle/useGuardrailsFineTuningEnabled";
import {
  GUARDRAILS_DEFAULT_TAB,
  GUARDRAILS_TABS,
} from "@/v2/constants/guardrails";
import PoliciesTab from "@/v2/pages/GuardrailsPage/PoliciesTab/PoliciesTab";
import ModelsTab from "@/v2/pages/GuardrailsPage/ModelsTab/ModelsTab";

/**
 * Policies, and the models their rules can run, in one place. The active tab lives in a query
 * parameter, as the Configuration page keeps its own, so it survives a reload and is linkable.
 * Without fine-tuning on the deployment there is nothing but policies, and no tabs.
 */
const GuardrailsPage: React.FunctionComponent = () => {
  const { isEnabled: isFineTuningEnabled, isLoaded } =
    useGuardrailsFineTuningEnabled();
  const [tab, setTab] = useQueryParam("tab", StringParam);

  const activeTab =
    isFineTuningEnabled && tab === GUARDRAILS_TABS.MODELS
      ? GUARDRAILS_TABS.MODELS
      : GUARDRAILS_DEFAULT_TAB;

  // A link to the Models tab on a deployment without fine-tuning lands on the policies, and says
  // so in the URL. Not before the toggles have answered: on a hard load they read as off first.
  useEffect(() => {
    if (!isLoaded) return;
    if (isFineTuningEnabled && !tab) {
      setTab(GUARDRAILS_DEFAULT_TAB, "replaceIn");
    } else if (!isFineTuningEnabled && tab) {
      setTab(undefined, "replaceIn");
    }
  }, [isLoaded, isFineTuningEnabled, tab, setTab]);

  if (!isFineTuningEnabled) {
    return (
      <div className="flex min-h-full flex-col pt-4">
        <PoliciesTab />
      </div>
    );
  }

  return (
    <div className="flex min-h-full flex-col pt-4">
      <Tabs
        value={activeTab}
        onValueChange={(value) => setTab(value, "replaceIn")}
        className="flex min-h-0 flex-1 flex-col"
      >
        <TabsList variant="underline" className="mb-4">
          <TabsTrigger variant="underline" value={GUARDRAILS_TABS.POLICIES}>
            Policies
          </TabsTrigger>
          <TabsTrigger variant="underline" value={GUARDRAILS_TABS.MODELS}>
            Models
          </TabsTrigger>
        </TabsList>
        <TabsContent value={GUARDRAILS_TABS.POLICIES} className="flex-1">
          <PoliciesTab />
        </TabsContent>
        <TabsContent value={GUARDRAILS_TABS.MODELS} className="flex-1">
          <ModelsTab />
        </TabsContent>
      </Tabs>
    </div>
  );
};

export default GuardrailsPage;

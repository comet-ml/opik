import React from "react";
import { IntegrationExplorer } from "@/v2/pages-shared/onboarding/IntegrationExplorer";

type FirstTracePageProps = {
  source: string;
  banner?: React.ReactNode;
  onSkip?: () => void;
};

// The "test" variant of Get started. OnboardingIntegrationsPage is the control.
const FirstTracePage: React.FC<FirstTracePageProps> = ({
  source,
  banner,
  onSkip,
}) => (
  <div className="mx-auto w-full max-w-5xl pb-10">
    <div className="mb-3 mt-6 flex items-center justify-between md:mt-10">
      <h1 className="md:comet-title-xl comet-title-l">Get started with Opik</h1>
      {banner}
    </div>
    <p className="comet-body-s mb-10 text-muted-slate">
      Opik helps you improve your LLM features by tracking what happens behind
      the scenes. Integrate Opik to unlock evaluations, experiments, and
      debugging.
    </p>

    <IntegrationExplorer source={source}>
      <IntegrationExplorer.FirstTrace />
      <div className="mb-4 flex flex-col justify-between gap-6 md:flex-row md:items-center">
        <IntegrationExplorer.Search />
        <div className="flex flex-wrap items-center gap-6 md:gap-3">
          <IntegrationExplorer.GetHelp />
          <IntegrationExplorer.Skip onSkip={onSkip} />
        </div>
      </div>

      <IntegrationExplorer.Tabs>
        <IntegrationExplorer.Grid isFirstTraceTest />
      </IntegrationExplorer.Tabs>
    </IntegrationExplorer>
  </div>
);

export default FirstTracePage;

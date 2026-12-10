import React from "react";
import { Link } from "@tanstack/react-router";
import { Button } from "@/ui/button";
import usePluginsStore from "@/store/PluginsStore";
import { useActiveWorkspaceName } from "@/store/AppStore";
import { CONFIGURATION_TABS } from "@/v2/constants/configuration";
import { Span } from "@/types/traces";
import {
  unpricedModelsOf,
  unpricedReason,
  unpricedSpansLabel,
} from "./unpriced";

type NoPriceNoteProps = {
  spans: Pick<Span, "model" | "provider">[];
  scope: "span" | "trace";
};

const modelLabel = ({ model, provider }: { model: string; provider: string }) =>
  `${model} (${provider || "no provider"})`;

const CostCenterLine: React.FC = () => {
  const workspaceName = useActiveWorkspaceName();
  // Only the Comet plugin installs the Members tab, and inside Comet prices live on EM's admin page, not in Opik.
  const isInsideComet = usePluginsStore((state) =>
    Boolean(state.CollaboratorsTab),
  );

  if (isInsideComet) {
    return (
      <p className="comet-body-xs text-muted-slate">
        An organization admin can add a price in Admin → Organization → Opik
        cost center.
      </p>
    );
  }

  return (
    <Button variant="link" size="2xs" className="justify-start px-0" asChild>
      <Link
        to="/$workspaceName/configuration"
        params={{ workspaceName }}
        search={{ tab: CONFIGURATION_TABS.COST_CENTER }}
      >
        Add a price in the Cost center
      </Link>
    </Button>
  );
};

const NoPriceNote: React.FC<NoPriceNoteProps> = ({ spans, scope }) => {
  const models = unpricedModelsOf(spans);

  let explanation: React.ReactNode;
  if (scope === "span") {
    explanation = <p className="comet-body-xs">{unpricedReason(spans[0])}</p>;
  } else if (models.length === 1) {
    explanation = (
      <p className="comet-body-xs">
        {unpricedSpansLabel(spans.length)}: {modelLabel(models[0])}.
      </p>
    );
  } else {
    explanation = (
      <>
        <p className="comet-body-xs">{unpricedSpansLabel(spans.length)}:</p>
        <ul className="comet-body-xs list-disc pl-4">
          {models.map((entry) => (
            <li key={`${entry.model}\u0000${entry.provider}`}>
              {modelLabel(entry)}
            </li>
          ))}
        </ul>
      </>
    );
  }

  return (
    <div className="flex flex-col items-start gap-1">
      {explanation}
      <CostCenterLine />
    </div>
  );
};

export default NoPriceNote;

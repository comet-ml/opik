import React from "react";
import { Span } from "@/types/traces";
import CostCenterLink from "./CostCenterLink";
import {
  modelKey,
  unpricedModelLabel,
  unpricedModelsOf,
  unpricedReason,
  unpricedSpansLabel,
} from "./unpriced";

type NoPriceNoteProps = {
  spans: Pick<Span, "model" | "provider">[];
  scope: "span" | "trace";
  showsCostCenterLink?: boolean;
};

const NoPriceNote: React.FC<NoPriceNoteProps> = ({
  spans,
  scope,
  showsCostCenterLink = true,
}) => {
  const models = unpricedModelsOf(spans);

  let explanation: React.ReactNode;
  if (scope === "span") {
    explanation = <p className="comet-body-xs">{unpricedReason(spans[0])}</p>;
  } else if (models.length === 1) {
    explanation = (
      <p className="comet-body-xs">
        {unpricedSpansLabel(spans.length)}: {unpricedModelLabel(models[0])}.
      </p>
    );
  } else {
    explanation = (
      <>
        <p className="comet-body-xs">{unpricedSpansLabel(spans.length)}:</p>
        <ul className="comet-body-xs list-disc pl-4">
          {models.map((entry) => (
            <li key={modelKey(entry)}>{unpricedModelLabel(entry)}</li>
          ))}
        </ul>
      </>
    );
  }

  return (
    <div className="flex flex-col items-start gap-1">
      {explanation}
      {showsCostCenterLink && <CostCenterLink action="add a price" />}
    </div>
  );
};

export default NoPriceNote;

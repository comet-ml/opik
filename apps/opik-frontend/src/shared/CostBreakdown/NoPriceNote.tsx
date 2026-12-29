import React from "react";
import { Span } from "@/types/traces";
import { Tag } from "@/ui/tag";
import useModelPriceResolve from "@/api/model-prices/useModelPriceResolve";
import CostCenterLink from "./CostCenterLink";
import {
  UnpricedModel,
  modelKey,
  rowProvidersModelLabel,
  rowProvidersReason,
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

// A span with no provider only reaches Any provider rows, so the organization's rows for the model under a provider
// don't price it, and the note names them instead of asking for a price the organization already has.
const useRowProviders = (model: string) =>
  useModelPriceResolve({ model }).data?.row_providers ?? [];

const NoProviderReason: React.FC<{ model: string }> = ({ model }) => {
  const rowProviders = useRowProviders(model);
  return (
    <p className="comet-body-xs">
      {rowProviders.length
        ? rowProvidersReason(model, rowProviders)
        : unpricedReason({ model, provider: "" })}
    </p>
  );
};

const UnpricedModelText: React.FC<{ entry: UnpricedModel }> = ({ entry }) => {
  const rowProviders = useRowProviders(entry.model);
  return rowProviders.length
    ? rowProvidersModelLabel(entry.model, rowProviders)
    : unpricedModelLabel(entry);
};

const modelText = (entry: UnpricedModel) =>
  entry.provider ? (
    unpricedModelLabel(entry)
  ) : (
    <UnpricedModelText entry={entry} />
  );

const NoPriceNote: React.FC<NoPriceNoteProps> = ({
  spans,
  scope,
  showsCostCenterLink = true,
}) => {
  const models = unpricedModelsOf(spans);
  const hasNoProvider = scope === "span" && !models[0]?.provider;

  let explanation: React.ReactNode;
  if (hasNoProvider) {
    explanation = (
      <>
        <Tag size="sm" variant="gray">
          Provider: none
        </Tag>
        <NoProviderReason model={models[0].model} />
      </>
    );
  } else if (scope === "span") {
    explanation = <p className="comet-body-xs">{unpricedReason(spans[0])}</p>;
  } else if (models.length === 1) {
    explanation = (
      <p className="comet-body-xs">
        {unpricedSpansLabel(spans.length)}: {modelText(models[0])}.
      </p>
    );
  } else {
    explanation = (
      <>
        <p className="comet-body-xs">{unpricedSpansLabel(spans.length)}:</p>
        <ul className="comet-body-xs list-disc pl-4">
          {models.map((entry) => (
            <li key={modelKey(entry)}>{modelText(entry)}</li>
          ))}
        </ul>
      </>
    );
  }

  return (
    <div className="flex flex-col items-start gap-1">
      {explanation}
      {showsCostCenterLink && (
        <CostCenterLink
          action={hasNoProvider ? "add an Any provider row" : "add a price"}
        />
      )}
    </div>
  );
};

export default NoPriceNote;

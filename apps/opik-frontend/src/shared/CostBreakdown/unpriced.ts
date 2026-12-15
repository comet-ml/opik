import isNil from "lodash/isNil";
import isNumber from "lodash/isNumber";
import uniqBy from "lodash/uniqBy";
import { Span, SPAN_TYPE } from "@/types/traces";
import { ANY_PROVIDER_LABEL } from "@/lib/model-prices";

type UnpricedCandidate = Pick<
  Span,
  "type" | "model" | "provider" | "usage" | "total_estimated_cost"
>;

// Usage keys follow each provider's own format (prompt_tokens, prompt_token_count, input_tokens…), so any positive count
// counts.
const hasTokens = (usage?: object) =>
  Object.values(usage ?? {}).some((value) => isNumber(value) && value > 0);

export const isUnpricedLlmSpan = (span: UnpricedCandidate) =>
  span.type === SPAN_TYPE.llm &&
  Boolean(span.model?.trim()) &&
  hasTokens(span.usage) &&
  isNil(span.total_estimated_cost);

export const unpricedSpansOf = <T extends UnpricedCandidate>(
  spans: readonly T[] = [],
) => spans.filter(isUnpricedLlmSpan);

export const noPriceSpansOf = <T extends UnpricedCandidate>({
  cost,
  span,
  traceSpans,
}: {
  cost?: number;
  span?: T;
  traceSpans?: readonly T[];
}): T[] => (isNil(cost) ? unpricedSpansOf(span ? [span] : traceSpans) : []);

const NO_PROVIDER_REASON =
  "no provider, so Opik can't look up a built-in price";

export const unpricedReason = ({
  model,
  provider,
}: Pick<Span, "model" | "provider">) =>
  provider?.trim()
    ? `Opik has no price for ${model} on ${provider}, so this span's cost isn't counted.`
    : `This span has ${NO_PROVIDER_REASON} for ${model}.`;

export type UnpricedModel = { model: string; provider: string };

export const modelKey = ({ model, provider }: UnpricedModel) =>
  `${model}\u0000${provider}`;

export const unpricedModelsOf = (
  spans: readonly Pick<Span, "model" | "provider">[],
): UnpricedModel[] =>
  uniqBy(
    spans.map(({ model, provider }) => ({
      model: model ?? "",
      provider: provider?.trim() ?? "",
    })),
    modelKey,
  );

export const unpricedModelLabel = ({ model, provider }: UnpricedModel) =>
  provider ? `${model} (${provider})` : `${model} (${NO_PROVIDER_REASON})`;

const listOf = (names: string[]) =>
  names.length > 1
    ? `${names.slice(0, -1).join(", ")} and ${names[names.length - 1]}`
    : names.join("");

const ONLY_ANY_PROVIDER = `only an ${ANY_PROVIDER_LABEL} row prices spans with no provider`;

export const rowProvidersReason = (model: string, rowProviders: string[]) =>
  `Your organization's ${model} ${
    rowProviders.length === 1 ? "row is" : "rows are"
  } for ${listOf(rowProviders)}, but ${ONLY_ANY_PROVIDER}.`;

export const rowProvidersModelLabel = (model: string, rowProviders: string[]) =>
  `${model} (no provider: your rows for it are for ${listOf(
    rowProviders,
  )}, and ${ONLY_ANY_PROVIDER})`;

export const unpricedSpansLabel = (count: number) =>
  count === 1 ? "1 LLM span has no price" : `${count} LLM spans have no price`;

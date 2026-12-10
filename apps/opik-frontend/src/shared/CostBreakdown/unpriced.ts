import isNil from "lodash/isNil";
import isNumber from "lodash/isNumber";
import uniqBy from "lodash/uniqBy";
import { Span, SPAN_TYPE } from "@/types/traces";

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

export const unpricedReason = ({
  model,
  provider,
}: Pick<Span, "model" | "provider">) =>
  provider?.trim()
    ? `Opik has no price for ${model} on ${provider}, so this span's cost isn't counted.`
    : `This span has no provider, so Opik can't look up a built-in price for ${model}.`;

export const unpricedModelsOf = (
  spans: readonly Pick<Span, "model" | "provider">[],
) =>
  uniqBy(
    spans.map(({ model, provider }) => ({
      model: model ?? "",
      provider: provider?.trim() ?? "",
    })),
    ({ model, provider }) => `${model}\u0000${provider}`,
  );

export const unpricedSpansLabel = (count: number) =>
  count === 1 ? "1 LLM span has no price" : `${count} LLM spans have no price`;

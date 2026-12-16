import {
  CatalogEntry,
  CatalogType,
  catalogTypeLabel,
  describePricedBy,
  isCatalogType,
  pricedByLabelOf,
} from "@/lib/model-prices";
import { formatPrice } from "@/shared/CostBreakdown/format";
import { PROVIDERS } from "@/constants/providers";
import { PROVIDER_TYPE } from "@/types/providers";

export const RESTORE_DEFAULTS_LABEL = "Restore all defaults";
export const DELETE_MODEL_LABEL = "Delete model";

// LiteLLM splits some providers into several names (vertex_ai-language-models,
// bedrock_converse, ollama_chat); each family has one logo.
const PROVIDER_FAMILIES: [string, PROVIDER_TYPE][] = [
  ["vertex_ai", PROVIDER_TYPE.VERTEX_AI],
  ["bedrock", PROVIDER_TYPE.BEDROCK],
  ["ollama", PROVIDER_TYPE.OLLAMA],
];

export const providerIconOf = (provider: string) => {
  const family = PROVIDER_FAMILIES.find(([prefix]) =>
    provider.startsWith(prefix),
  );
  return PROVIDERS[(family ? family[1] : provider) as PROVIDER_TYPE]?.icon;
};

export const TYPE_DESCRIPTIONS: Record<CatalogType, string> = {
  default: "Opik's public price",
  override: "Your price, used instead of Opik's",
  custom: "A model Opik has no price for, priced by your organization",
  alias: "Uses another model's prices",
};

type PriceFromOf = Pick<CatalogEntry, "type" | "pricedBy" | "builtIn" | "row">;

const aliasTargetOf = ({ row }: Pick<CatalogEntry, "row">) =>
  row?.kind === "alias" ? row.alias_of?.model : undefined;

export const priceFromLabelOf = (
  entry: Pick<CatalogEntry, "type" | "row" | "pricedBy">,
) =>
  aliasTargetOf(entry) ||
  (entry.pricedBy
    ? pricedByLabelOf(entry.pricedBy)
    : catalogTypeLabel(entry.type));

export const typeDescriptionOf = (entry: PriceFromOf) => {
  if (entry.pricedBy) return describePricedBy(entry.pricedBy);
  const target = aliasTargetOf(entry);
  if (target) return `Uses ${target}'s prices`;
  const input = formatPrice(entry.builtIn?.input_price);
  const output = formatPrice(entry.builtIn?.output_price);
  if (entry.type === "override" && input && output) {
    return `${TYPE_DESCRIPTIONS.override} (input ${input}, output ${output} per 1M tokens)`;
  }
  return isCatalogType(entry.type) ? TYPE_DESCRIPTIONS[entry.type] : undefined;
};

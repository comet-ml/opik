import React from "react";
import { Braces } from "lucide-react";
import { ModelPriceFieldDef, resolveUsageProvider } from "@/lib/model-prices";
import CopyButton from "@/shared/CopyButton/CopyButton";
import ExpandableHint from "./ExpandableHint";

const EXAMPLE_AMOUNT = 3;

const OPENAI_USAGE = {
  input: "prompt_tokens",
  output: "completion_tokens",
  cached: "Cached tokens are counted inside prompt_tokens.",
};

// Opik reads these providers' usage in Anthropic's format, where input_tokens leaves the cache out (UsageFormats in
// the backend); every other provider is read as OpenAI's, where prompt_tokens includes it.
const ANTHROPIC_PROVIDERS = ["anthropic", "vertex_ai-anthropic_models"];
const ANTHROPIC_USAGE = {
  input: "input_tokens",
  output: "output_tokens",
  cached: "Cached tokens are counted apart from input_tokens.",
};

type UsageHintProps = {
  fields: ModelPriceFieldDef[];
  provider: string;
  model: string;
  hasTokenPrices: boolean;
  hasCacheRead: boolean;
  hasCacheWrite: boolean;
};

const UsageHint: React.FC<UsageHintProps> = ({
  fields,
  provider,
  model,
  hasTokenPrices,
  hasCacheRead,
  hasCacheWrite,
}) => {
  // A built-in token field is counted inside the provider's own token counts; the organization's fields, token ones
  // too, are read from the span's usage by their key.
  const sent = fields.filter(
    (field) => !(field.built_in && field.unit === "token"),
  );
  if (!sent.length) return null;

  const format = ANTHROPIC_PROVIDERS.includes(
    resolveUsageProvider(provider, model) ?? "",
  )
    ? ANTHROPIC_USAGE
    : OPENAI_USAGE;
  const entries: [string, number][] = [
    ...(hasTokenPrices
      ? ([
          [format.input, 1200],
          [format.output, 400],
        ] as [string, number][])
      : []),
    ...(hasCacheRead
      ? ([["cache_read_input_tokens", 300]] as [string, number][])
      : []),
    ...(hasCacheWrite
      ? ([["cache_creation_input_tokens", 100]] as [string, number][])
      : []),
    ...sent.map((field): [string, number] => [field.field_key, EXAMPLE_AMOUNT]),
  ];
  const usage = `"usage": {\n${entries
    .map(([key, amount]) => `  "${key}": ${amount}`)
    .join(",\n")}\n}`;

  return (
    <ExpandableHint
      label="What your spans should send"
      icon={<Braces className="size-3.5 shrink-0" />}
      contentTestId="usage-hint"
    >
      <p>
        Opik reads each priced field from the span&apos;s usage, under the
        field&apos;s key.
      </p>
      <div className="overflow-hidden rounded-md border bg-background">
        <div className="flex items-center justify-between border-b py-1 pl-3 pr-1">
          <span>Example span usage</span>
          <CopyButton text={usage} message="Example copied" size="icon-2xs" />
        </div>
        <pre className="comet-code overflow-x-auto px-3 py-2 text-foreground">
          {usage}
        </pre>
      </div>
      <ul className="list-disc space-y-1 pl-4">
        <li>The numbers are only examples.</li>
        {(hasCacheRead || hasCacheWrite) && <li>{format.cached}</li>}
        <li>Keys an integration reports under original_usage count too.</li>
      </ul>
    </ExpandableHint>
  );
};

export default UsageHint;

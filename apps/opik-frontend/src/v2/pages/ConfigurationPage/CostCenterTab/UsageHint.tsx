import React from "react";
import { Braces } from "lucide-react";
import { ModelPriceFieldDef } from "@/lib/model-prices";
import ExpandableHint from "./ExpandableHint";

const EXAMPLE_AMOUNT = 3;

type UsageHintProps = {
  fields: ModelPriceFieldDef[];
  hasTokenPrices: boolean;
};

const UsageHint: React.FC<UsageHintProps> = ({ fields, hasTokenPrices }) => {
  // A token field is counted inside the provider's own token counts, so only the others need a key a span sends.
  const sent = fields.filter((field) => field.unit !== "token");
  if (!sent.length) return null;

  const entries: [string, number][] = [
    ...(hasTokenPrices
      ? ([
          ["prompt_tokens", 1200],
          ["completion_tokens", 400],
        ] as [string, number][])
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
        Opik counts each priced field from the span&apos;s usage, under the
        field&apos;s key. A span of this model would send:
      </p>
      <pre className="comet-code overflow-x-auto rounded-md bg-background px-3 py-2 text-foreground">
        {usage}
      </pre>
      <p>Keys an integration reports under original_usage count too.</p>
    </ExpandableHint>
  );
};

export default UsageHint;

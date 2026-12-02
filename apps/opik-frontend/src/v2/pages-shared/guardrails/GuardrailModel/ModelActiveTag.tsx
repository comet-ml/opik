import React from "react";

import { Tag, TagProps } from "@/ui/tag";
import { isModelUsable } from "@/lib/guardrail-models";
import { GuardrailModel } from "@/types/guardrails";

type ModelActiveTagProps = {
  model: GuardrailModel;
  size?: TagProps["size"];
};

/** Whether a rule can use the model: it has a serving run. A model has no status of its own. */
const ModelActiveTag: React.FC<ModelActiveTagProps> = ({
  model,
  size = "sm",
}) => {
  const isUsable = isModelUsable(model);
  return (
    <Tag size={size} variant={isUsable ? "green" : "gray"}>
      {isUsable ? "Active" : "Not active"}
    </Tag>
  );
};

export default ModelActiveTag;

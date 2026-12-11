import React from "react";

import { Tag, TagProps } from "@/ui/tag";
import { isModelUsable } from "@/lib/guardrail-models";
import { GuardrailModel } from "@/types/guardrails";

type ModelReadyTagProps = {
  model: GuardrailModel;
  size?: TagProps["size"];
};

const ModelReadyTag: React.FC<ModelReadyTagProps> = ({
  model,
  size = "sm",
}) => {
  const isReady = isModelUsable(model);
  return (
    <Tag size={size} variant={isReady ? "green" : "gray"}>
      {isReady ? "Ready" : "Not ready"}
    </Tag>
  );
};

export default ModelReadyTag;

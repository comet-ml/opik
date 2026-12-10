import React, { useCallback, useMemo } from "react";
import isEmpty from "lodash/isEmpty";
import omit from "lodash/omit";

import ExtraBodyParametersInput from "@/v2/pages-shared/llm/PromptModelSettings/providerConfigs/ExtraBodyParametersInput";

// Opik writes the thinking level under custom_parameters.thinking, so the box leaves it to the level control.
const THINKING_KEY = "thinking";

const TOOLTIP =
  "Settings from Google's GenerateContentConfig, sent with each request: temperature, topP, topK, seed, frequencyPenalty, presencePenalty, maxOutputTokens, stopSequences, responseLogprobs, logprobs, mediaResolution and safetySettings. A key here replaces the same setting above.";

interface GeminiExtraBodyParametersProps {
  customParameters: Record<string, unknown> | null | undefined;
  onChange: (configs: {
    custom_parameters: Record<string, unknown> | null;
  }) => void;
}

const GeminiExtraBodyParameters = ({
  customParameters,
  onChange,
}: GeminiExtraBodyParametersProps) => {
  const thinking = customParameters?.[THINKING_KEY];
  // Memoized because the editor resets its text whenever the value it is given changes identity.
  const extraBody = useMemo(() => {
    const keys = omit(customParameters ?? {}, THINKING_KEY);
    return isEmpty(keys) ? null : keys;
  }, [customParameters]);

  const handleChange = useCallback(
    (value: Record<string, unknown> | null) => {
      const next = {
        ...value,
        ...(thinking !== undefined && { [THINKING_KEY]: thinking }),
      };
      onChange({ custom_parameters: isEmpty(next) ? null : next });
    },
    [thinking, onChange],
  );

  return (
    <ExtraBodyParametersInput
      value={extraBody}
      onChange={handleChange}
      tooltip={TOOLTIP}
      placeholder='{"topK": 40}'
    />
  );
};

export default GeminiExtraBodyParameters;

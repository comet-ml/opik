import { useCallback, useRef, useState } from "react";

import {
  TrainingDatasetValidation,
  validateTrainingDatasetFile,
} from "@/lib/guardrail-models";
import {
  GUARDRAIL_MODEL_DATASET_MAX_SIZE_MB,
  GUARDRAIL_MODEL_DATASET_MAX_TEXT_LENGTH,
} from "@/constants/guardrail-models";

export default function useLatestFilePick(
  apply: (pick: TrainingDatasetValidation) => void,
) {
  const pickRef = useRef(0);
  const [isValidating, setIsValidating] = useState(false);

  const handleFileSelect = useCallback(
    async (picked: File | undefined) => {
      const pick = ++pickRef.current;
      apply({ file: undefined, errors: undefined });
      if (!picked) {
        setIsValidating(false);
        return;
      }

      setIsValidating(true);
      const checked = await validateTrainingDatasetFile(picked, {
        maxSizeMB: GUARDRAIL_MODEL_DATASET_MAX_SIZE_MB,
        maxTextLength: GUARDRAIL_MODEL_DATASET_MAX_TEXT_LENGTH,
      });
      if (pick !== pickRef.current) return;
      setIsValidating(false);
      apply(checked);
    },
    [apply],
  );

  return { handleFileSelect, isValidating };
}

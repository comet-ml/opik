import { useCallback, useRef, useState } from "react";

import { validateTrainingDatasetFile } from "@/lib/file";
import {
  GUARDRAIL_MODEL_DATASET_MAX_SIZE_MB,
  GUARDRAIL_MODEL_DATASET_MAX_TEXT_LENGTH,
} from "@/constants/guardrail-models";

export type TrainingDatasetPick = Awaited<
  ReturnType<typeof validateTrainingDatasetFile>
>;

/**
 * A training dataset as it is picked: checked, then kept through `apply`. Each pick is numbered,
 * so the check of a file picked earlier cannot land on a later one, and `apply` first clears the
 * pick, so a submit during the check has nothing to send.
 */
export default function useLatestFilePick(
  apply: (pick: TrainingDatasetPick) => void,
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

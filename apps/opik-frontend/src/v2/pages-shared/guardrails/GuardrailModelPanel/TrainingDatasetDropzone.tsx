import React from "react";

import FileDropzone from "@/shared/FileDropzone/FileDropzone";
import { TRAINING_DATASET_ACCEPTED_TYPES } from "@/lib/guardrail-models";
import {
  GUARDRAIL_MODEL_DATASET_MAX_ROWS,
  GUARDRAIL_MODEL_DATASET_MAX_SIZE_MB,
  GUARDRAIL_MODEL_DATASET_MIN_ROWS,
  GUARDRAIL_MODEL_DATASET_MIN_ROWS_PER_LABEL,
} from "@/constants/guardrail-models";

type TrainingDatasetDropzoneProps = {
  file: File | undefined;
  errors?: string[];
  onFileSelect: (file: File | undefined) => void;
  disabled?: boolean;
};

const TrainingDatasetDropzone: React.FunctionComponent<
  TrainingDatasetDropzoneProps
> = (props) => (
  <FileDropzone
    {...props}
    accept={TRAINING_DATASET_ACCEPTED_TYPES}
    className="min-h-[160px]"
    hint={
      <>
        A .jsonl file of up to {GUARDRAIL_MODEL_DATASET_MAX_SIZE_MB} MB, one row
        per line: {`{"text": "…", "label": "yes"}`}, yes meaning the text
        violates. {GUARDRAIL_MODEL_DATASET_MIN_ROWS} to{" "}
        {GUARDRAIL_MODEL_DATASET_MAX_ROWS.toLocaleString("en-US")} rows, at
        least {GUARDRAIL_MODEL_DATASET_MIN_ROWS_PER_LABEL} per label.
      </>
    }
  />
);

export default TrainingDatasetDropzone;

import React, { useCallback, useRef, useState } from "react";
import { FileTerminal, X } from "lucide-react";

import { cn } from "@/lib/utils";
import { FormErrorSkeleton } from "@/ui/form";
import { TRAINING_DATASET_ACCEPTED_TYPES } from "@/lib/file";
import {
  GUARDRAIL_MODEL_DATASET_MAX_ROWS,
  GUARDRAIL_MODEL_DATASET_MAX_SIZE_MB,
  GUARDRAIL_MODEL_DATASET_MIN_ROWS,
  GUARDRAIL_MODEL_DATASET_MIN_ROWS_PER_LABEL,
} from "@/constants/guardrail-models";

type TrainingDatasetDropzoneProps = {
  file: File | undefined;
  /**
   * Everything wrong with the file, whether this browser found it or the server did. The server's
   * problems arrive one per line and are rendered as they are, newlines and all.
   */
  errors?: string[];
  onFileSelect: (file: File | undefined) => void;
  disabled?: boolean;
};

/** Drag and drop or browse, then a chip that can be cleared, as the dataset import does it. */
const TrainingDatasetDropzone: React.FunctionComponent<
  TrainingDatasetDropzoneProps
> = ({ file, errors, onFileSelect, disabled = false }) => {
  const fileInputRef = useRef<HTMLInputElement>(null);
  const [isDragOver, setIsDragOver] = useState(false);
  // The rejected file's name, so the chip still shows what was picked when validation refused it.
  const [attemptedName, setAttemptedName] = useState<string | undefined>(
    undefined,
  );

  const handleSelect = useCallback(
    (event: React.ChangeEvent<HTMLInputElement>) => {
      const picked = event.target.files?.[0] ?? undefined;
      if (fileInputRef.current) {
        fileInputRef.current.value = "";
      }
      setAttemptedName(picked?.name);
      onFileSelect(picked);
    },
    [onFileSelect],
  );

  const handleDrop = useCallback(
    (event: React.DragEvent<HTMLDivElement>) => {
      event.preventDefault();
      setIsDragOver(false);
      if (disabled) return;
      const dropped = event.dataTransfer.files?.[0] ?? undefined;
      setAttemptedName(dropped?.name);
      onFileSelect(dropped);
    },
    [disabled, onFileSelect],
  );

  const clearFile = useCallback(() => {
    setAttemptedName(undefined);
    onFileSelect(undefined);
  }, [onFileSelect]);

  const browse = useCallback(() => {
    if (!disabled) fileInputRef.current?.click();
  }, [disabled]);

  const fileName = file?.name ?? attemptedName;
  const hasErrors = Boolean(errors?.length);

  const control = fileName ? (
    <div
      className={cn(
        "flex items-center gap-1.5 rounded-md border border-[var(--upload-chip-border)] bg-[var(--upload-chip-bg)] px-2 py-1",
        hasErrors && "border-destructive",
      )}
    >
      <button
        type="button"
        onClick={clearFile}
        className="shrink-0 text-light-slate hover:text-foreground"
        aria-label="Remove file"
        disabled={disabled}
      >
        <X className="size-3.5" />
      </button>
      <div className="flex size-4 shrink-0 items-center justify-center rounded bg-[var(--upload-chip-icon-bg)]">
        <FileTerminal className="size-2.5 text-foreground" />
      </div>
      <span className="comet-body-s truncate text-foreground">{fileName}</span>
    </div>
  ) : (
    <div
      className={cn(
        "group flex min-h-[160px] flex-col items-center justify-center rounded-md border border-dashed border-border p-6 text-foreground transition-colors",
        {
          "cursor-not-allowed opacity-50": disabled,
          "cursor-pointer hover:border-primary hover:bg-toggle-outline-active":
            !disabled,
          "border-primary bg-toggle-outline-active": isDragOver && !disabled,
          "border-destructive": hasErrors,
        },
      )}
      onClick={disabled ? undefined : browse}
      onDragOver={(event) => {
        if (!disabled) {
          event.preventDefault();
          setIsDragOver(true);
        }
      }}
      onDragLeave={() => setIsDragOver(false)}
      onDrop={disabled ? undefined : handleDrop}
    >
      <input
        ref={fileInputRef}
        type="file"
        accept={TRAINING_DATASET_ACCEPTED_TYPES}
        className="hidden"
        disabled={disabled}
        onChange={handleSelect}
        data-testid="training-dataset-input"
      />
      <div className="flex flex-col items-center gap-1 text-center">
        <p className="comet-body-s">
          Drop file here, or{" "}
          <button
            type="button"
            className="text-primary hover:underline group-hover:underline"
            onClick={(event) => {
              event.stopPropagation();
              browse();
            }}
            disabled={disabled}
          >
            Browse files
          </button>
        </p>
        <p className="comet-body-xs text-muted-slate">
          A .jsonl file of up to {GUARDRAIL_MODEL_DATASET_MAX_SIZE_MB} MB, one
          row per line: {`{"text": "…", "label": "yes"}`}, yes meaning the text
          violates. {GUARDRAIL_MODEL_DATASET_MIN_ROWS} to{" "}
          {GUARDRAIL_MODEL_DATASET_MAX_ROWS.toLocaleString("en-US")} rows, at
          least {GUARDRAIL_MODEL_DATASET_MIN_ROWS_PER_LABEL} per label.
        </p>
      </div>
    </div>
  );

  return (
    <div>
      {control}
      {hasErrors && (
        <FormErrorSkeleton className="mt-1.5 flex flex-col gap-1">
          {errors!.map((error) => (
            <span key={error} className="whitespace-pre-wrap">
              {error}
            </span>
          ))}
        </FormErrorSkeleton>
      )}
    </div>
  );
};

export default TrainingDatasetDropzone;

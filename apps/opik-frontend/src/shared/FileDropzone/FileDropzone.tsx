import React, { useCallback, useRef, useState } from "react";
import { FileTerminal, TriangleAlert, X } from "lucide-react";

import { cn } from "@/lib/utils";

type FileDropzoneProps = {
  file: File | undefined;
  errors?: string[];
  accept: string;
  hint: React.ReactNode;
  onFileSelect: (file: File | undefined) => void;
  disabled?: boolean;
  className?: string;
};

const FileDropzone: React.FC<FileDropzoneProps> = ({
  file,
  errors,
  accept,
  hint,
  onFileSelect,
  disabled = false,
  className,
}) => {
  const fileInputRef = useRef<HTMLInputElement>(null);
  const [isDragOver, setIsDragOver] = useState(false);
  // Track the latest dropped name so we can show a chip even when the file
  // failed validation (the caller only keeps valid files in `file`).
  const [attemptedName, setAttemptedName] = useState<string | undefined>(
    undefined,
  );

  const handleSelect = useCallback(
    (e: React.ChangeEvent<HTMLInputElement>) => {
      const f = e.target.files?.[0] ?? undefined;
      if (fileInputRef.current) {
        fileInputRef.current.value = "";
      }
      setAttemptedName(f?.name);
      onFileSelect(f);
    },
    [onFileSelect],
  );

  const handleDrop = useCallback(
    (e: React.DragEvent<HTMLDivElement>) => {
      e.preventDefault();
      setIsDragOver(false);
      if (disabled) return;
      const f = e.dataTransfer.files?.[0] ?? undefined;
      setAttemptedName(f?.name);
      onFileSelect(f);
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
  const showChip = Boolean(fileName) && (Boolean(file) || hasErrors);

  const control = showChip ? (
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
        "group flex min-h-[280px] flex-col items-center justify-center rounded-md border border-dashed border-border p-6 text-foreground transition-colors",
        {
          "cursor-not-allowed opacity-50": disabled,
          "cursor-pointer hover:border-primary hover:bg-toggle-outline-active":
            !disabled,
          "border-primary bg-toggle-outline-active": isDragOver && !disabled,
          "border-destructive": hasErrors,
        },
        className,
      )}
      onClick={disabled ? undefined : browse}
      onDragOver={(e) => {
        if (!disabled) {
          e.preventDefault();
          setIsDragOver(true);
        }
      }}
      onDragLeave={() => setIsDragOver(false)}
      onDrop={disabled ? undefined : handleDrop}
    >
      <input
        ref={fileInputRef}
        type="file"
        accept={accept}
        className="hidden"
        disabled={disabled}
        onChange={handleSelect}
      />
      <div className="flex flex-col items-center gap-1 text-center">
        <p className="comet-body-s">
          Drop file here, or{" "}
          <button
            type="button"
            className="text-primary hover:underline group-hover:underline"
            onClick={(e) => {
              e.stopPropagation();
              browse();
            }}
            disabled={disabled}
          >
            Browse files
          </button>
        </p>
        <p className="comet-body-xs text-muted-slate">{hint}</p>
      </div>
    </div>
  );

  return (
    <div>
      {control}
      {hasErrors && (
        <div
          role="alert"
          className="comet-body-xs mt-1.5 flex items-start text-destructive"
        >
          <TriangleAlert className="mr-1 mt-0.5 size-3 shrink-0" />
          <div className="flex flex-col gap-1">
            {errors!.map((error) => (
              <span key={error} className="whitespace-pre-wrap">
                {error}
              </span>
            ))}
          </div>
        </div>
      )}
    </div>
  );
};

export default FileDropzone;

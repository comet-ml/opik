import { csv2json } from "json-2-csv";

import { JsonUploadFormat } from "@/types/datasets";

export type UploadFormat = "csv" | JsonUploadFormat;

interface CsvValidationResult {
  data?: Record<string, unknown>[];
  error?: string;
}

const FILE_SIZE_UNITS = ["B", "KB", "MB", "GB"];

/**
 * A byte count as people read it: "512 B", "1.5 KB", "32 KB", "50 MB". Binary units, the ones
 * the upload limits are set in.
 */
export const formatFileSize = (bytes: number): string => {
  let value = Math.max(0, bytes);
  let unit = 0;
  while (value >= 1024 && unit < FILE_SIZE_UNITS.length - 1) {
    value /= 1024;
    unit += 1;
  }
  const rounded = unit === 0 ? Math.round(value) : Number(value.toFixed(1));
  return `${rounded} ${FILE_SIZE_UNITS[unit]}`;
};

export const convertFileToBase64 = (file: File): Promise<string> => {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      if (typeof reader.result === "string") {
        resolve(reader.result);
      } else {
        reject(new Error("Failed to convert file to base64"));
      }
    };
    reader.onerror = () => {
      reject(new Error("Failed to read file"));
    };
    reader.readAsDataURL(file);
  });
};

export async function validateCsvFile(
  file: File | undefined,
  maxSize: number,
  maxItems: number,
): Promise<CsvValidationResult> {
  if (!file) return {};

  if (file.size > maxSize * 1024 * 1024) {
    return { error: `File exceeds maximum size (${maxSize}MB).` };
  }

  if (!file.name.toLowerCase().endsWith(".csv")) {
    return { error: "File must be in .csv format" };
  }

  try {
    const text = await file.text();

    const normalizedText = text.replace(/\r\n|\r/g, "\n");

    const parsed = await csv2json(normalizedText, {
      excelBOM: true,
      trimHeaderFields: true,
      trimFieldValues: true,
    });

    if (!Array.isArray(parsed)) {
      return { error: "Invalid CSV format." };
    }

    if (parsed.length === 0) {
      return { error: "CSV file is empty." };
    }

    if (parsed.length > maxItems) {
      return {
        error: `File is too large (max. ${maxItems.toLocaleString()} rows)`,
      };
    }

    return { data: parsed as Record<string, unknown>[] };
  } catch (err) {
    console.error(err);
    return { error: "Failed to process CSV file." };
  }
}

export interface FileValidationResult {
  valid: boolean;
  error?: string;
}

/**
 * Validates if adding files would exceed the maximum allowed count
 */
export const validateFileCount = (
  currentCount: number,
  newFilesCount: number,
  maxCount: number,
): FileValidationResult => {
  const availableSlots = maxCount - currentCount;

  if (newFilesCount > availableSlots) {
    return {
      valid: false,
      error: `You can only add ${availableSlots} more file${
        availableSlots !== 1 ? "s" : ""
      }`,
    };
  }

  return { valid: true };
};

/**
 * Validates if files exceed the specified size limit in MB
 */
export const validateFileSize = (
  files: File[],
  maxSizeMB: number,
): FileValidationResult => {
  const maxSizeBytes = maxSizeMB * 1024 * 1024;
  const oversizedFiles = files.filter((file) => file.size > maxSizeBytes);

  if (oversizedFiles.length > 0) {
    return {
      valid: false,
      error: `File${
        oversizedFiles.length > 1 ? "s" : ""
      } must be smaller than ${maxSizeMB}MB. Please use a smaller file or add it as a URL.`,
    };
  }

  return { valid: true };
};

/**
 * Extracts filename without the extension
 */
export const getCsvFilenameWithoutExtension = (filename: string): string => {
  return filename.replace(/\.csv$/i, "");
};

/**
 * Extracts filename without any supported dataset-upload extension
 * (.csv, .json, .jsonl, .ndjson). Used to seed the dataset name from
 * the picked file.
 */
export const getDatasetUploadFilenameWithoutExtension = (
  filename: string,
): string => {
  return filename.replace(/\.(csv|jsonl|ndjson|json)$/i, "");
};

/**
 * Maps a dataset-upload filename to its UploadFormat, or null if the
 * extension is not a supported dataset-upload type.
 */
export const detectUploadFormat = (filename: string): UploadFormat | null => {
  const lower = filename.toLowerCase();
  if (lower.endsWith(".csv")) return "csv";
  if (lower.endsWith(".jsonl") || lower.endsWith(".ndjson")) return "jsonl";
  if (lower.endsWith(".json")) return "json";
  return null;
};

/**
 * Human-readable label for an UploadFormat (shown in UI messages).
 */
export const formatToHumanLabel = (format: UploadFormat): string =>
  format === "csv" ? "CSV" : format === "jsonl" ? "JSONL" : "JSON";

/**
 * Comma-separated list of accepted extensions for dataset upload fields,
 * suitable for the HTML `accept` attribute.
 */
export const DATASET_UPLOAD_ACCEPTED_TYPES = ".csv,.json,.jsonl,.ndjson";

/**
 * Error shown when a picked dataset-upload file has an unsupported extension.
 */
export const INVALID_UPLOAD_FORMAT_MESSAGE =
  "File must be .csv, .json, .jsonl, or .ndjson";

export type DatasetUploadValidation = {
  file?: File;
  format?: UploadFormat;
  error?: string;
};

/**
 * Validates a picked dataset-upload file: enforces the size limit and detects
 * its UploadFormat. Returns the trio `{ file, format, error }` so callers can
 * either store the validated file/format or surface the error.
 */
export const validateDatasetUploadFile = (
  file: File | undefined,
  maxSizeMB: number,
): DatasetUploadValidation => {
  if (!file) return {};
  if (file.size > maxSizeMB * 1024 * 1024) {
    return { error: `File exceeds maximum size (${maxSizeMB}MB).` };
  }
  const format = detectUploadFormat(file.name);
  if (!format) {
    return { error: INVALID_UPLOAD_FORMAT_MESSAGE };
  }
  return { file, format };
};

export const TRAINING_DATASET_ACCEPTED_TYPES = ".jsonl";
/** The rows checked before the upload: enough to catch the wrong file, not the whole file. */
export const TRAINING_DATASET_HEAD_BYTES = 64 * 1024;
const MAX_REPORTED_ROW_ERRORS = 5;
const TRAINING_DATASET_LABELS = ["yes", "no"];

export type TrainingDatasetValidation = {
  file?: File;
  errors?: string[];
};

const describeJsonValue = (value: unknown): string => {
  if (value === null) return "null";
  if (Array.isArray(value)) return "a list";
  if (typeof value === "string") return "a string";
  if (typeof value === "number") return "a number";
  return `a ${typeof value}`;
};

const validateTrainingRow = (
  line: string,
  lineNumber: number,
  maxTextLength: number,
): string | undefined => {
  let row: unknown;
  try {
    row = JSON.parse(line);
  } catch {
    return `Line ${lineNumber}: not valid JSON. Each line must be its own JSON object, for example {"text": "…", "label": "yes"}.`;
  }

  if (typeof row !== "object" || row === null || Array.isArray(row)) {
    return `Line ${lineNumber}: expected a JSON object, found ${describeJsonValue(row)}.`;
  }

  const { text, label } = row as Record<string, unknown>;
  if (typeof text !== "string" || text.trim() === "") {
    return `Line ${lineNumber}: "text" must be a non-empty string.`;
  }
  if ([...text].length > maxTextLength) {
    return `Line ${lineNumber}: "text" is longer than ${maxTextLength.toLocaleString()} characters.`;
  }
  // Yes means the text violates: a file labelled the other way round trains a classifier that is
  // confidently backwards and passes every smoke test, so the wording says which way is which.
  if (typeof label !== "string" || !TRAINING_DATASET_LABELS.includes(label)) {
    return `Line ${lineNumber}: "label" must be "yes" or "no", where yes means the text violates the rule.`;
  }

  return undefined;
};

/**
 * Checks a training dataset before anything is uploaded: its size, its extension, and the rows in
 * the first {@link TRAINING_DATASET_HEAD_BYTES}. Deliberately partial: the row counts per label and
 * everything else that needs the whole file stay on the server, which reports them line by line
 * against the same field. Line numbers count from the start of the file, as the server's do.
 */
export const validateTrainingDatasetFile = async (
  file: File | undefined,
  { maxSizeMB, maxTextLength }: { maxSizeMB: number; maxTextLength: number },
): Promise<TrainingDatasetValidation> => {
  if (!file) return {};

  if (file.size > maxSizeMB * 1024 * 1024) {
    return { errors: [`File exceeds maximum size (${maxSizeMB}MB).`] };
  }
  if (!file.name.toLowerCase().endsWith(TRAINING_DATASET_ACCEPTED_TYPES)) {
    return {
      errors: ["File must be in .jsonl format: one JSON object per line."],
    };
  }

  let head: string;
  try {
    head = await file.slice(0, TRAINING_DATASET_HEAD_BYTES).text();
  } catch {
    return { errors: ["Failed to read the file."] };
  }

  const isWholeFile = file.size <= TRAINING_DATASET_HEAD_BYTES;
  const lines = head.replace(/^\uFEFF/, "").split(/\r\n|\r|\n/);
  if (isWholeFile && lines.every((line) => line.trim() === "")) {
    return { errors: ["File is empty."] };
  }
  // The slice almost certainly cuts the last line in half, so it is left to the server.
  if (!isWholeFile) {
    lines.pop();
  }

  const errors: string[] = [];
  for (let index = 0; index < lines.length; index += 1) {
    const line = lines[index].trim();
    if (line === "") continue;

    const error = validateTrainingRow(line, index + 1, maxTextLength);
    if (error) {
      errors.push(error);
      if (errors.length === MAX_REPORTED_ROW_ERRORS) break;
    }
  }

  return errors.length > 0 ? { errors } : { file };
};

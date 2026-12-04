import { describe, expect, it } from "vitest";

import { validateTrainingDatasetFile } from "./file";

const LIMITS = { maxSizeMB: 50, maxTextLength: 20 };

const jsonl = (rows: string[], name = "train.jsonl") =>
  new File([rows.join("\n")], name, { type: "application/octet-stream" });

describe("validateTrainingDatasetFile", () => {
  it("accepts rows of text and a yes/no label, blank lines and a BOM included", async () => {
    const file = new File(
      [
        "\uFEFF",
        '{"text": "refund now", "label": "yes"}\r\n',
        "\n",
        '{"text": "hello", "label": "no"}',
      ],
      "train.jsonl",
    );

    await expect(validateTrainingDatasetFile(file, LIMITS)).resolves.toEqual({
      file,
    });
  });

  it("refuses a file that is not .jsonl before reading it", async () => {
    const result = await validateTrainingDatasetFile(
      jsonl(['{"text": "a", "label": "yes"}'], "train.csv"),
      LIMITS,
    );

    expect(result.errors).toEqual([
      "File must be in .jsonl format: one JSON object per line.",
    ]);
  });

  it.each([
    [
      "not json",
      'Line 1: not valid JSON. Each line must be its own JSON object, for example {"text": "…", "label": "yes"}.',
    ],
    ['["a"]', "Line 1: expected a JSON object, found a list."],
    [
      '{"text": "", "label": "yes"}',
      'Line 1: "text" must be a non-empty string.',
    ],
    [
      '{"text": "' + "x".repeat(21) + '", "label": "yes"}',
      'Line 1: "text" is longer than 20 characters.',
    ],
    [
      '{"text": "a", "label": true}',
      'Line 1: "label" must be "yes" or "no", where yes means the text violates the rule.',
    ],
    [
      '{"text": "a"}',
      'Line 1: "label" must be "yes" or "no", where yes means the text violates the rule.',
    ],
  ])("reports the row %s with its line number", async (row, message) => {
    const result = await validateTrainingDatasetFile(jsonl([row]), LIMITS);

    expect(result.file).toBeUndefined();
    expect(result.errors).toEqual([message]);
  });

  it("reports at most five rows, numbered from the start of the file", async () => {
    const rows = Array.from({ length: 8 }, () => "bad");
    const result = await validateTrainingDatasetFile(jsonl(rows), LIMITS);

    expect(result.errors).toHaveLength(5);
    expect(result.errors?.[4]).toMatch(/^Line 5:/);
  });

  it("refuses an empty file and a file over the size limit", async () => {
    await expect(
      validateTrainingDatasetFile(jsonl(["", " "]), LIMITS),
    ).resolves.toEqual({ errors: ["File is empty."] });
    await expect(
      validateTrainingDatasetFile(jsonl(["x".repeat(2 * 1024 * 1024)]), {
        ...LIMITS,
        maxSizeMB: 1,
      }),
    ).resolves.toEqual({ errors: ["File exceeds maximum size (1MB)."] });
  });
});

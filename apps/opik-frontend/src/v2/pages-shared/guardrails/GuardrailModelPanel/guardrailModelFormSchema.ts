import { z } from "zod";

import {
  GUARDRAIL_MODEL_DESCRIPTION_MAX_LENGTH,
  GUARDRAIL_MODEL_NAME_MAX_LENGTH,
  GUARDRAIL_MODEL_PROMPT_MAX_LENGTH,
} from "@/constants/guardrail-models";

export const PROMPT_REQUIRED_MESSAGE =
  "Describe what the model should flag: this is the question it is trained and judges with";
export const FILE_REQUIRED_MESSAGE = "A labelled .jsonl file is required";

/**
 * The backend's own limits, copied rather than invented, so the form refuses exactly what the API
 * refuses. The file's contents are checked when it is picked, not here: reading it is asynchronous.
 */
export const guardrailModelFormSchema = z.object({
  name: z
    .string()
    .trim()
    .min(1, "Name is required")
    .max(
      GUARDRAIL_MODEL_NAME_MAX_LENGTH,
      `Name cannot exceed ${GUARDRAIL_MODEL_NAME_MAX_LENGTH} characters`,
    ),
  // A note for people that the classifier never sees.
  description: z
    .string()
    .trim()
    .max(
      GUARDRAIL_MODEL_DESCRIPTION_MAX_LENGTH,
      `Description cannot exceed ${GUARDRAIL_MODEL_DESCRIPTION_MAX_LENGTH} characters`,
    ),
  prompt: z
    .string()
    .trim()
    .min(1, PROMPT_REQUIRED_MESSAGE)
    .max(
      GUARDRAIL_MODEL_PROMPT_MAX_LENGTH,
      `Prompt cannot exceed ${GUARDRAIL_MODEL_PROMPT_MAX_LENGTH.toLocaleString()} characters`,
    ),
  file: z.instanceof(File, { message: FILE_REQUIRED_MESSAGE }),
});

export type GuardrailModelFormValues = z.infer<typeof guardrailModelFormSchema>;

/** The editable part of an existing model: the prompt applies from the next check, with no retrain. */
export const guardrailModelEditSchema = guardrailModelFormSchema.pick({
  description: true,
  prompt: true,
});

export type GuardrailModelEditValues = z.infer<typeof guardrailModelEditSchema>;

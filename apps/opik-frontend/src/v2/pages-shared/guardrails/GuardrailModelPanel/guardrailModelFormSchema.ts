import { z } from "zod";

import {
  GUARDRAIL_MODEL_DESCRIPTION_MAX_LENGTH,
  GUARDRAIL_MODEL_NAME_MAX_LENGTH,
  GUARDRAIL_MODEL_PROMPT_MAX_LENGTH,
} from "@/constants/guardrail-models";

const PROMPT_REQUIRED_MESSAGE =
  "Describe what the model should flag: this is the question it is trained and judges with";
export const FILE_REQUIRED_MESSAGE = "A labelled .jsonl file is required";

export const guardrailModelFormSchema = z.object({
  name: z
    .string()
    .trim()
    .min(1, "Name is required")
    .max(
      GUARDRAIL_MODEL_NAME_MAX_LENGTH,
      `Name cannot exceed ${GUARDRAIL_MODEL_NAME_MAX_LENGTH} characters`,
    ),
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
  // Unset until a file is picked, and required on submit.
  file: z
    .instanceof(File)
    .optional()
    .pipe(z.instanceof(File, { message: FILE_REQUIRED_MESSAGE })),
});

export type GuardrailModelFormInput = z.input<typeof guardrailModelFormSchema>;
export type GuardrailModelFormValues = z.output<
  typeof guardrailModelFormSchema
>;

export const guardrailModelEditSchema = guardrailModelFormSchema.pick({
  description: true,
  prompt: true,
});

export type GuardrailModelEditValues = z.infer<typeof guardrailModelEditSchema>;

export enum GuardrailTypes {
  TOPIC = "TOPIC",
  PII = "PII",
  LLM_JUDGE = "LLM_JUDGE",
  PROMPT_INJECTION = "PROMPT_INJECTION",
  CUSTOM_CLASSIFIER = "CUSTOM_CLASSIFIER",
}

export enum GuardrailResult {
  PASSED = "passed",
  FAILED = "failed",
}

export enum PiiSupportedEntities {
  BANK_ACCOUNT = "BANK_ACCOUNT",
  CREDIT_CARD = "CREDIT_CARD",
  CRYPTO = "CRYPTO",
  DATE_TIME = "DATE_TIME",
  EMAIL_ADDRESS = "EMAIL_ADDRESS",
  GOVERNMENT_ID = "GOVERNMENT_ID",
  IBAN_CODE = "IBAN_CODE",
  IP_ADDRESS = "IP_ADDRESS",
  NRP = "NRP",
  LOCATION = "LOCATION",
  PERSON = "PERSON",
  PHONE_NUMBER = "PHONE_NUMBER",
  MEDICAL_LICENSE = "MEDICAL_LICENSE",
  URL = "URL",

  US_BANK_NUMBER = "US_BANK_NUMBER",
  US_DRIVER_LICENSE = "US_DRIVER_LICENSE",
  US_ITIN = "US_ITIN",
  US_PASSPORT = "US_PASSPORT",
  US_SSN = "US_SSN",

  UK_NHS = "UK_NHS",
  UK_NINO = "UK_NINO",
  UK_PASSPORT = "UK_PASSPORT",

  ES_NIF = "ES_NIF",
  ES_NIE = "ES_NIE",
  ES_DNI = "ES_DNI",
  ES_CIF = "ES_CIF",

  IT_FISCAL_CODE = "IT_FISCAL_CODE",

  PL_PESEL = "PL_PESEL",
  PL_NIP = "PL_NIP",
  PL_ID = "PL_ID",

  SG_NRIC_FIN = "SG_NRIC_FIN",

  AU_ABN = "AU_ABN",
  AU_ACN = "AU_ACN",
  AU_TFN = "AU_TFN",

  IN_AADHAAR = "IN_AADHAAR",
  IN_PAN = "IN_PAN",

  FI_HETU = "FI_HETU",
}

export type GuardrailValidationScore = {
  name: PiiSupportedEntities | string;
  score: number;
};

export type GuardrailValidationCheck = {
  name: GuardrailTypes;
  result: GuardrailResult;
  items: GuardrailValidationScore[];
};
export type GuardrailValidation = {
  span_id: string;
  checks: GuardrailValidationCheck[];
};
export type GuardrailComputedResult = {
  name: GuardrailTypes;
  status: GuardrailResult;
};

/**
 * When a stored policy applies: `on_request` when the SDK names it, `global` on every check in
 * the workspace.
 */
export enum GUARDRAIL_EXECUTION_SCOPE {
  ON_REQUEST = "on_request",
  GLOBAL = "global",
}

export type PiiRuleConfig = {
  entities: string[];
};

/** At least one of the two lists is set. */
export type TopicRuleConfig = {
  allowed_topics?: string[];
  restricted_topics?: string[];
};

export type PromptInjectionRuleConfig = Record<string, never>;

export type CustomClassifierRuleConfig =
  | { prompt: string; model_id?: never }
  | { model_id: string; prompt?: never };

/**
 * One check of a policy. `type` discriminates the shape of `config`, and a policy holds at most
 * one rule per type, which is what makes the form a toggle per type.
 */
export type GuardrailPolicyRule =
  | { type: GuardrailTypes.PII; config: PiiRuleConfig }
  | { type: GuardrailTypes.TOPIC; config: TopicRuleConfig }
  | {
      type: GuardrailTypes.PROMPT_INJECTION;
      config: PromptInjectionRuleConfig;
    }
  | {
      type: GuardrailTypes.CUSTOM_CLASSIFIER;
      config: CustomClassifierRuleConfig;
    };

export type GuardrailPolicyRuleType = GuardrailPolicyRule["type"];

export type GuardrailPolicy = {
  id: string;
  name: string;
  description?: string;
  execution_scope: GUARDRAIL_EXECUTION_SCOPE;
  rules: GuardrailPolicyRule[];
  created_at: string;
  created_by: string;
  last_updated_at: string;
  last_updated_by: string;
};

export enum GUARDRAIL_TRAINING_RUN_STATUS {
  QUEUED = "queued",
  RUNNING = "running",
  COMPLETED = "completed",
  FAILED = "failed",
  CANCELLED = "cancelled",
}

export type GuardrailTrainingDataset = {
  rows: number;
  rows_yes: number;
  rows_no: number;
  bytes: number;
};

export type GuardrailTrainingRunMetadata = {
  layout?: number;
  dataset_run_id?: string;
  dataset?: GuardrailTrainingDataset;
  submitted_at?: string;
  detail?: string;
  retryable?: boolean;
  started_at?: string;
  epochs_completed?: number;
  partial?: boolean;
};

export type GuardrailTrainingRun = {
  id: string;
  model_id: string;
  status: GUARDRAIL_TRAINING_RUN_STATUS;
  status_message?: string;
  attempt: number;
  metadata?: GuardrailTrainingRunMetadata;
  finished_at?: string;
  created_at: string;
  created_by: string;
  last_updated_at: string;
  last_updated_by: string;
};

export type GuardrailModelConfig = {
  version?: number;
  prompt: string;
};

export type GuardrailModel = {
  id: string;
  name: string;
  description?: string;
  config: GuardrailModelConfig;
  serving_run?: GuardrailTrainingRun | null;
  latest_run?: GuardrailTrainingRun | null;
  created_at: string;
  created_by: string;
  last_updated_at: string;
  last_updated_by: string;
};

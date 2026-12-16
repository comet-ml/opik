export enum GUARDRAILS_TABS {
  POLICIES = "policies",
  MODELS = "models",
}

export const GUARDRAILS_DEFAULT_TAB = GUARDRAILS_TABS.POLICIES;

export const GUARDRAILS_ACTION_PARAM = "action";
export const GUARDRAILS_CREATE_ACTION = "create";

/**
 * The policy the Guardrails page should open. Policies have no route of their own (they open in a
 * panel), so this is what makes one linkable.
 */
export const GUARDRAILS_POLICY_PARAM = "policyId";

export const GUARDRAILS_MODEL_PARAM = "modelId";

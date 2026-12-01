/**
 * The Guardrails page's tabs, held in a query parameter as the Configuration page holds its own, so
 * the tab survives a reload and is linkable. The Models tab exists only while the deployment has
 * guardrails fine-tuning on.
 */
export enum GUARDRAILS_TABS {
  POLICIES = "policies",
  MODELS = "models",
}

export const GUARDRAILS_DEFAULT_TAB = GUARDRAILS_TABS.POLICIES;

/**
 * Asks the Models tab to open its create panel as it arrives, and is cleared on arrival so a reload
 * does not reopen the panel. The rule editor's "Fine-tune a model" link uses it from the policy
 * panel, which cannot reach into the tab's state.
 */
export const GUARDRAILS_ACTION_PARAM = "action";
export const GUARDRAILS_CREATE_ACTION = "create";

/**
 * The policy the Guardrails page should open. Policies have no route of their own (they open in a
 * panel), so this is what makes one linkable.
 */
export const GUARDRAILS_POLICY_PARAM = "policyId";

/** The model the Models tab should open, for the same reason. */
export const GUARDRAILS_MODEL_PARAM = "modelId";

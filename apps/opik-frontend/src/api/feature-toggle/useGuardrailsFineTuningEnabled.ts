import useAppStore from "@/store/AppStore";
import useFeatureToggle from "@/api/feature-toggle/useFeatureToggle";
import { FeatureToggleKeys } from "@/types/feature-toggles";

/**
 * Read from the toggles query itself rather than the provider's state, so a hard load can tell
 * "not answered yet" from "off": the page must not drop a Models tab link, and the policy editor
 * must not turn a model rule into a prompt rule, while that is unknown. A request that failed has
 * not answered either; once it has, a later failed refetch keeps the last answer.
 */
export default function useGuardrailsFineTuningEnabled() {
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const { data } = useFeatureToggle({ workspaceName });

  return {
    isEnabled: Boolean(
      data?.[FeatureToggleKeys.GUARDRAILS_FINE_TUNING_ENABLED],
    ),
    isLoaded: data !== undefined,
  };
}

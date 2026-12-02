import useAppStore from "@/store/AppStore";
import useFeatureToggle from "@/api/feature-toggle/useFeatureToggle";
import { FeatureToggleKeys } from "@/types/feature-toggles";

/**
 * Read from the toggles query itself rather than the provider's state, so a hard load can tell
 * "not answered yet" from "off": the page must not drop a Models tab link while that is unknown.
 */
export default function useGuardrailsFineTuningEnabled() {
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const { data, isPending } = useFeatureToggle({ workspaceName });

  return {
    isEnabled: Boolean(
      data?.[FeatureToggleKeys.GUARDRAILS_FINE_TUNING_ENABLED],
    ),
    isLoaded: !isPending,
  };
}

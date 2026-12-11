import useFeatureToggle from "@/api/feature-toggle/useFeatureToggle";
import { useActiveWorkspaceName } from "@/store/AppStore";
import { FeatureToggleKeys } from "@/types/feature-toggles";

export default function useGuardrailsFineTuningEnabled() {
  const workspaceName = useActiveWorkspaceName();
  const { data } = useFeatureToggle({ workspaceName });

  return {
    isEnabled: Boolean(
      data?.[FeatureToggleKeys.GUARDRAILS_FINE_TUNING_ENABLED],
    ),
    isLoaded: data !== undefined,
  };
}

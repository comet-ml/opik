import { describe, expect, it, vi } from "vitest";
import { renderHook } from "@testing-library/react";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import useCanUseOptimizationStudio from "./useCanUseOptimizationStudio";

const { isEnabled, hasPermission } = vi.hoisted(() => ({
  isEnabled: vi.fn(),
  hasPermission: vi.fn(),
}));

vi.mock("@/contexts/feature-toggles-provider", () => ({
  useIsFeatureEnabled: (feature: FeatureToggleKeys) => isEnabled(feature),
}));

vi.mock("@/contexts/PermissionsContext", () => ({
  usePermissions: () => ({
    permissions: { canUseOptimizationStudio: hasPermission() },
  }),
}));

describe("useCanUseOptimizationStudio", () => {
  it.each([
    { permission: true, runsEnabled: true, expected: true },
    { permission: true, runsEnabled: false, expected: false },
    { permission: false, runsEnabled: true, expected: false },
  ])(
    "permission=$permission, runs enabled=$runsEnabled -> $expected",
    ({ permission, runsEnabled, expected }) => {
      hasPermission.mockReturnValue(permission);
      isEnabled.mockReturnValue(runsEnabled);

      const { result } = renderHook(() => useCanUseOptimizationStudio());

      expect(isEnabled).toHaveBeenCalledWith(
        FeatureToggleKeys.OPTIMIZATION_STUDIO_RUNS_ENABLED,
      );
      expect(result.current).toBe(expected);
    },
  );
});

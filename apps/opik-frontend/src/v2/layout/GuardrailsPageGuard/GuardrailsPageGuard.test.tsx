import { render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";

import { PermissionsProvider } from "@/contexts/PermissionsContext";
import { DEFAULT_PERMISSIONS } from "@/types/permissions";
import GuardrailsPageGuard from "./index";

const mocks = vi.hoisted(() => ({ isEnabled: true }));

vi.mock("@/api/guardrail-policies/useGuardrailsEnabled", () => ({
  default: () => ({
    isEnabled: mocks.isEnabled,
    isPending: false,
    isError: false,
    refetch: vi.fn(),
  }),
}));
vi.mock("@tanstack/react-router", () => ({
  Outlet: () => <div data-testid="guardrails-page" />,
  useRouter: () => ({ state: { location: {} } }),
}));

const NO_PERMISSION =
  "You don't have permissions to view guardrails in this workspace.";
const NOT_ENABLED = "Guardrails are not enabled for this workspace.";

describe("GuardrailsPageGuard", () => {
  it.each([
    [true, true, null],
    [true, false, NO_PERMISSION],
    // Not enabled wins: granting the permission can't help there.
    [false, true, NOT_ENABLED],
    [false, false, NOT_ENABLED],
  ])(
    "enabled=%s, canViewGuardrailPolicies=%s shows %s",
    (isEnabled, canViewGuardrailPolicies, message) => {
      mocks.isEnabled = isEnabled;
      render(
        <PermissionsProvider
          value={{
            ...DEFAULT_PERMISSIONS,
            permissions: {
              ...DEFAULT_PERMISSIONS.permissions,
              canViewGuardrailPolicies,
            },
          }}
        >
          <GuardrailsPageGuard />
        </PermissionsProvider>,
      );

      if (message) {
        expect(screen.getByText(message)).toBeInTheDocument();
        expect(screen.queryByTestId("guardrails-page")).toBeNull();
      } else {
        expect(screen.getByTestId("guardrails-page")).toBeInTheDocument();
      }
    },
  );
});

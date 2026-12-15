import { render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";

import { PermissionsProvider } from "@/contexts/PermissionsContext";
import { DEFAULT_PERMISSIONS } from "@/types/permissions";
import { MenuItem } from "@/v2/layout/SideBar/MenuItem/SidebarMenuItem";
import WorkspaceSidebarContent from "./WorkspaceSidebarContent";

const mocks = vi.hoisted(() => ({ isEnabled: true }));

vi.mock("@/api/guardrail-policies/useGuardrailsEnabled", () => ({
  default: () => ({ isEnabled: mocks.isEnabled }),
}));
vi.mock(
  "@/v2/layout/SideBar/MenuItem/SidebarMenuItem",
  async (importOriginal) => ({
    ...(await importOriginal<object>()),
    default: ({ item }: { item: MenuItem }) => <li>{item.label}</li>,
  }),
);
vi.mock("@/v2/layout/SideBar/GitHubStarListItem/GitHubStarListItem", () => ({
  default: () => null,
}));
vi.mock("@/v2/layout/SideBar/BackToProjectButton", () => ({
  default: () => null,
}));

describe("WorkspaceSidebarContent", () => {
  it.each([
    [true, true, true],
    [true, false, false],
    [false, true, false],
  ])(
    "enabled=%s, canViewGuardrailPolicies=%s shows Guardrails: %s",
    (isEnabled, canViewGuardrailPolicies, shown) => {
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
          <WorkspaceSidebarContent expanded />
        </PermissionsProvider>,
      );

      expect(screen.queryByText("Guardrails") !== null).toBe(shown);
      expect(screen.getByText("Projects")).toBeInTheDocument();
    },
  );
});

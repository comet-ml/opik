import { renderHook } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";

import useUserPermission from "./useUserPermission";
import { ManagementPermissionsNames, UserPermission } from "./types";

const WORKSPACE = "test-workspace";

const mocks = vi.hoisted(() => ({
  permissions: [] as UserPermission[],
}));

vi.mock("@/store/AppStore", () => ({
  default: (selector: (state: { activeWorkspaceName: string }) => unknown) =>
    selector({ activeWorkspaceName: "test-workspace" }),
  useLoggedInUserName: () => "test-user",
}));
vi.mock("./useCurrentOrganization", () => ({
  default: () => ({ id: "org-id", role: "MEMBER" }),
}));
vi.mock("./useUserPermissions", () => ({
  default: () => ({
    data: [{ workspaceName: WORKSPACE, permissions: mocks.permissions }],
    isPending: false,
  }),
}));

const grant = (
  values: Partial<Record<ManagementPermissionsNames, boolean>>,
): UserPermission[] =>
  Object.entries(values).map(([permissionName, value]) => ({
    permissionName: permissionName as ManagementPermissionsNames,
    permissionValue: value ? "true" : "false",
  }));

describe("useUserPermission", () => {
  beforeEach(() => {
    mocks.permissions = [];
  });

  // Configuring a feature without being allowed to use it would leave settings no one can act on.
  it.each([
    [true, true, true],
    [true, false, false],
    [false, true, false],
    [false, false, false],
  ])(
    "diagnostics: use=%s, configure=%s gives canConfigureDiagnostics=%s",
    (use, configure, expected) => {
      mocks.permissions = grant({
        [ManagementPermissionsNames.DIAGNOSTICS_USE]: use,
        [ManagementPermissionsNames.DIAGNOSTICS_CONFIGURE]: configure,
      });

      const { result } = renderHook(() => useUserPermission());

      expect(result.current.canUseDiagnostics).toBe(use);
      expect(result.current.canConfigureDiagnostics).toBe(expected);
    },
  );

  it.each([
    [true, true, true],
    [true, false, false],
    [false, true, false],
    [false, false, false],
  ])(
    "daily briefing: use=%s, configure=%s gives canConfigureDailyBriefing=%s",
    (use, configure, expected) => {
      mocks.permissions = grant({
        [ManagementPermissionsNames.DAILY_BRIEFING_USE]: use,
        [ManagementPermissionsNames.DAILY_BRIEFING_CONFIGURE]: configure,
      });

      const { result } = renderHook(() => useUserPermission());

      expect(result.current.canUseDailyBriefing).toBe(use);
      expect(result.current.canConfigureDailyBriefing).toBe(expected);
    },
  );
});

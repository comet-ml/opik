import React from "react";
import { render, screen } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";

import { PermissionsProvider } from "@/contexts/PermissionsContext";
import { DEFAULT_PERMISSIONS } from "@/types/permissions";
import {
  OllieReport,
  ReportPreference,
  ReportStatus,
} from "@/types/ollie-reports";
import DailyBriefingSection from "./DailyBriefingSection";

const mocks = vi.hoisted(() => ({
  preference: undefined as ReportPreference | undefined,
  reports: [] as OllieReport[],
}));

vi.mock("@tanstack/react-router", () => ({
  useParams: () => ({ projectId: "project-id" }),
}));
vi.mock("@/api/projects/useReportPreference", () => ({
  default: () => ({ data: mocks.preference, isPending: false }),
}));
vi.mock("@/api/projects/useReports", () => ({
  default: () => ({ data: { content: mocks.reports }, isPending: false }),
}));
vi.mock("@/api/projects/useGenerateReportMutation", () => ({
  default: () => ({ mutate: vi.fn() }),
}));
vi.mock("@/api/projects/useUpdateReportPreferenceMutation", () => ({
  default: () => ({ mutate: vi.fn() }),
}));
vi.mock("@/shared/TooltipWrapper/TooltipWrapper", () => ({
  default: ({
    content,
    children,
  }: {
    content: string;
    children: React.ReactNode;
  }) => <div data-tooltip={content}>{children}</div>,
}));
vi.mock("./TurnOnDialog", () => ({ default: () => null }));
vi.mock("./SettingsDialog", () => ({ default: () => null }));
vi.mock("./ReportPanel", () => ({ default: () => null }));

const preference = (enabled: boolean): ReportPreference => ({
  project_id: "project-id",
  enabled,
  schedule_time: "07:00:00",
});

const report = (status: ReportStatus): OllieReport => ({
  id: `report-${status}`,
  project_id: "project-id",
  status,
  created_at: "2026-01-01T07:00:00Z",
  last_updated_at: "2026-01-01T07:00:00Z",
});

const renderSection = (
  canUseDailyBriefing: boolean,
  canConfigureDailyBriefing: boolean,
) =>
  render(
    <PermissionsProvider
      value={{
        ...DEFAULT_PERMISSIONS,
        permissions: {
          ...DEFAULT_PERMISSIONS.permissions,
          canUseDailyBriefing,
          canConfigureDailyBriefing,
        },
      }}
    >
      <DailyBriefingSection />
    </PermissionsProvider>,
  );

const shown = (name: string) => screen.queryByRole("button", { name }) !== null;

describe("DailyBriefingSection", () => {
  beforeEach(() => {
    mocks.preference = undefined;
    mocks.reports = [];
  });

  // The button, the permission it needs, and the briefing state that shows it.
  const BUTTONS: [string, "use" | "configure", boolean, ReportStatus[]][] = [
    ["Turn on daily briefing", "configure", false, []],
    ["Run now", "use", true, []],
    ["Run now", "use", true, [ReportStatus.COMPLETED]],
    ["Run again", "use", true, [ReportStatus.FAILED]],
    ["Reactivate", "configure", false, [ReportStatus.COMPLETED]],
  ];

  it.each(
    BUTTONS.flatMap((row) => [
      [...row, true],
      [...row, false],
    ]) as [string, "use" | "configure", boolean, ReportStatus[], boolean][],
  )(
    '"%s" needs %s (enabled=%s, reports=%j, granted=%s)',
    (button, permission, enabled, statuses, granted) => {
      mocks.preference = preference(enabled);
      mocks.reports = statuses.map(report);

      if (permission === "use") {
        renderSection(granted, false);
      } else {
        renderSection(true, granted);
      }

      expect(shown(button)).toBe(granted);
    },
  );

  it.each([true, false])(
    "the settings button needs configure (granted=%s)",
    (granted) => {
      mocks.preference = preference(true);

      const { container } = renderSection(true, granted);

      expect(
        container.querySelector('[data-tooltip="Briefing settings"]') !== null,
      ).toBe(granted);
    },
  );
});

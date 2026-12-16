import React from "react";
import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useDashboardStore } from "@/store/DashboardStore";
import useViewVersion from "@/api/views/useViewVersion";
import { DashboardWidget as DashboardWidgetType } from "@/types/dashboard";
import ViewWidget from "./ViewWidget";

vi.mock("@/api/views/useViewVersion");
vi.mock("@/icons/ollie-owl.svg?react", () => ({ default: () => null }));
const adapterState = vi.hoisted(() => ({
  current: { computedAt: 1, isFetching: false, inputError: null } as {
    computedAt: number | null;
    isFetching: boolean;
    inputError: { title: string; message: string } | null;
  },
}));
vi.mock("./useViewHostAdapter", () => ({
  default: () => ({
    adapter: { fetchInput: vi.fn(), theme: "light" },
    ...adapterState.current,
  }),
}));
vi.mock("opik-genui/ViewHost", async (importOriginal) => ({
  ...(await importOriginal<object>()),
  ViewHost: ({ view }: { view: { html: string } }) => <div>{view.html}</div>,
}));
vi.mock("./ViewWidgetActionsMenu", () => ({ default: () => null }));
vi.mock("@/shared/Dashboard/DashboardWidget/DashboardWidget", () => {
  const Pass = ({ children }: { children?: React.ReactNode }) => (
    <>{children}</>
  );
  const State = ({ title, message }: { title: string; message: string }) => (
    <div>
      {title}: {message}
    </div>
  );
  return {
    default: Object.assign(Pass, {
      PreviewHeader: () => null,
      Header: () => null,
      DragHandle: () => null,
      Content: Pass,
      EmptyState: State,
      ErrorState: State,
    }),
  };
});

const versionMock = vi.mocked(useViewVersion);

const viewWidget = (config: Record<string, unknown>): DashboardWidgetType =>
  ({
    id: "w-1",
    type: "view",
    title: "Cost by model",
    config,
  }) as unknown as DashboardWidgetType;

const renderWidget = (
  config: Record<string, unknown>,
  result: Partial<ReturnType<typeof useViewVersion>>,
) => {
  useDashboardStore.setState({
    sections: [
      { id: "s1", title: "Section", widgets: [viewWidget(config)], layout: [] },
    ],
    runtimeConfig: { dashboardId: "dash-1" } as never,
  });
  versionMock.mockReturnValue({
    data: undefined,
    isPending: false,
    error: null,
    ...result,
  } as never);
  render(<ViewWidget sectionId="s1" widgetId="w-1" />);
};

const storedVersion = (overrides: Record<string, unknown> = {}) => ({
  view_id: "v-1",
  version: 2,
  type: "html",
  engine_version: 1,
  inputs: { rows: { kind: "query", query_id: "q-1" } },
  html: "<p>the view</p>",
  ...overrides,
});

describe("ViewWidget", () => {
  beforeEach(() => {
    versionMock.mockReset();
    adapterState.current = {
      computedAt: 1,
      isFetching: false,
      inputError: null,
    };
  });
  afterEach(cleanup);

  it("loads the version the widget pins", () => {
    renderWidget(
      { view_id: "v-1", version: 2 },
      { data: storedVersion() as never },
    );

    expect(versionMock.mock.calls.at(-1)).toEqual([
      { viewId: "v-1", version: 2 },
      { enabled: true },
    ]);
    expect(screen.getByText("<p>the view</p>")).toBeTruthy();
  });

  it("shows an empty state without a view", () => {
    renderWidget({}, {});

    expect(versionMock.mock.calls.at(-1)?.[1]).toEqual({ enabled: false });
    expect(screen.getByText(/No view/)).toBeTruthy();
  });

  it("shows an error state when the version fails to load", () => {
    renderWidget(
      { view_id: "v-1", version: 9 },
      { error: new Error("not found") as never },
    );

    expect(screen.getByText(/View failed to load/)).toBeTruthy();
  });

  it("shows an error state for a view this engine cannot render", () => {
    renderWidget(
      { view_id: "v-1", version: 2 },
      { data: storedVersion({ engine_version: 99 }) as never },
    );

    expect(screen.getByText(/View not supported/)).toBeTruthy();
  });

  it("shows a skeleton while the version loads", () => {
    renderWidget({ view_id: "v-1", version: 2 }, { isPending: true });

    expect(screen.queryByText(/<p>/)).toBeNull();
    expect(screen.queryByText(/View/)).toBeNull();
  });

  it("explains a missing view permission instead of a raw error", () => {
    renderWidget(
      { view_id: "v-1", version: 2 },
      { error: { response: { status: 403 } } as never },
    );

    expect(screen.getByText(/No access to this view/)).toBeTruthy();
    expect(screen.queryByText(/View failed to load/)).toBeNull();
  });

  it("shows a query error as the widget's titled empty state", () => {
    adapterState.current = {
      computedAt: null,
      isFetching: false,
      inputError: {
        title: "Data is masked",
        message: "Views from custom queries can't be shown",
      },
    };
    renderWidget(
      { view_id: "v-1", version: 2 },
      { data: storedVersion() as never },
    );

    expect(screen.getByText(/Data is masked: Views from custom/)).toBeTruthy();
    expect(screen.queryByText("<p>the view</p>")).toBeNull();
  });
});

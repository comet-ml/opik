import { renderHook } from "@testing-library/react";
import { beforeEach, describe, expect, it } from "vitest";
import { useDashboardStore } from "@/store/DashboardStore";
import { DashboardWidget } from "@/types/dashboard";
import useViewStateAdapter, { savedViewState } from "./useViewStateAdapter";

const SAVED = { version: 2, state: { "table:#t": { sort: [] } } };

const widgetConfig = () =>
  useDashboardStore.getState().sections[0].widgets[0].config;

const renderAdapter = ({
  canSave = true,
  version = 2,
  saved = widgetConfig().view_state as unknown,
} = {}) =>
  renderHook(() =>
    useViewStateAdapter({
      sectionId: "s1",
      widgetId: "w-1",
      version,
      saved,
      canSave,
    }),
  ).result.current;

describe("useViewStateAdapter", () => {
  beforeEach(() => {
    useDashboardStore.setState({
      sections: [
        {
          id: "s1",
          title: "Section",
          widgets: [
            {
              id: "w-1",
              type: "view",
              title: "View",
              config: { view_id: "v-1", version: 2, view_state: SAVED },
            } as unknown as DashboardWidget,
          ],
          layout: [],
        },
      ],
    });
  });

  it("loads the state saved in the widget config for the pinned version", () => {
    expect(renderAdapter().loadState()).toEqual(SAVED.state);
  });

  it("starts clean when the pinned version changes", () => {
    expect(renderAdapter({ version: 3 }).loadState()).toBeNull();
  });

  it("refuses a malformed saved state", () => {
    expect(savedViewState({ version: 2, state: [1] }, 2)).toBeNull();
    expect(savedViewState("x", 2)).toBeNull();
    expect(savedViewState(SAVED, undefined)).toBeNull();
  });

  it("saves the state into the widget config where the dashboard is editable", () => {
    const adapter = renderAdapter();
    adapter.saveState({ "table:#t": { widths: { a: 120 } } });

    expect(widgetConfig()).toEqual({
      view_id: "v-1",
      version: 2,
      view_state: {
        version: 2,
        state: { "table:#t": { widths: { a: 120 } } },
      },
    });
    expect(adapter.loadState()).toEqual({
      "table:#t": { widths: { a: 120 } },
    });
  });

  it("keeps a read-only viewer's state for the session without saving it", () => {
    const adapter = renderAdapter({ canSave: false });
    adapter.saveState({ "table:#t": { sort: [{ id: "a", desc: true }] } });

    expect(widgetConfig().view_state).toEqual(SAVED);
    expect(adapter.loadState()).toEqual({
      "table:#t": { sort: [{ id: "a", desc: true }] },
    });
  });
});

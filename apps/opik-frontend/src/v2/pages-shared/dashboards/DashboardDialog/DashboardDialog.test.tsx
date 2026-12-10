import React from "react";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { beforeEach, describe, expect, it, vi } from "vitest";
import api from "@/api/api";
import useAppStore from "@/store/AppStore";
import { Dashboard } from "@/types/dashboard";
import DashboardDialog from "./DashboardDialog";

const navigate = vi.hoisted(() => vi.fn());

vi.mock("@tanstack/react-router", () => ({
  useNavigate: () => navigate,
}));

const renderDialog = (
  props: Partial<React.ComponentProps<typeof DashboardDialog>>,
) =>
  render(
    <QueryClientProvider client={new QueryClient()}>
      <DashboardDialog mode="create" open setOpen={vi.fn()} {...props} />
    </QueryClientProvider>,
  );

const fillAndSubmit = (name: string, description: string, button: string) => {
  fireEvent.change(screen.getByPlaceholderText("Dashboard name"), {
    target: { value: name },
  });
  if (!screen.queryByPlaceholderText("Dashboard description")) {
    fireEvent.click(screen.getByText("Description"));
  }
  fireEvent.change(screen.getByPlaceholderText("Dashboard description"), {
    target: { value: description },
  });
  fireEvent.click(screen.getByRole("button", { name: button }));
};

describe("DashboardDialog", () => {
  beforeEach(() => {
    vi.restoreAllMocks();
    navigate.mockClear();
    useAppStore.setState({ activeWorkspaceName: "ws" });
  });

  it("creates a project dashboard with its description and opens it", async () => {
    const post = vi.spyOn(api, "post").mockResolvedValue({
      headers: { location: "/v1/private/insights-views/d1" },
    });

    renderDialog({ projectId: "p1" });
    fillAndSubmit("Costs", "Spend per model", "Create dashboard");

    await waitFor(() => expect(navigate).toHaveBeenCalled());
    expect(post.mock.calls[0][0]).toContain("insights-views");
    expect(post.mock.calls[0][1]).toMatchObject({
      name: "Costs",
      description: "Spend per model",
      project_id: "p1",
    });
    expect(navigate).toHaveBeenCalledWith({
      to: "/$workspaceName/projects/$projectId/dashboards/$dashboardId",
      params: { workspaceName: "ws", projectId: "p1", dashboardId: "d1" },
    });
  });

  it("creates a workspace dashboard and opens it", async () => {
    const post = vi.spyOn(api, "post").mockResolvedValue({
      headers: { location: "/v1/private/dashboards/d2" },
    });

    renderDialog({});
    fillAndSubmit("Overview", "Everything", "Create dashboard");

    await waitFor(() => expect(navigate).toHaveBeenCalled());
    expect(post.mock.calls[0][0]).not.toContain("insights-views");
    expect(post.mock.calls[0][1]).not.toHaveProperty("project_id");
    expect(navigate).toHaveBeenCalledWith({
      to: "/$workspaceName/dashboards/$dashboardId",
      params: { workspaceName: "ws", dashboardId: "d2" },
    });
  });

  it("edits a project dashboard's description", async () => {
    const patch = vi.spyOn(api, "patch").mockResolvedValue({ data: {} });
    const dashboard = {
      id: "d1",
      name: "Costs",
      description: "",
      project_id: "p1",
    } as Dashboard;

    renderDialog({ mode: "edit", projectId: "p1", dashboard });
    fillAndSubmit("Costs", "Updated", "Update dashboard");

    await waitFor(() => expect(patch).toHaveBeenCalled());
    expect(patch.mock.calls[0][0]).toContain("insights-views");
    expect(patch.mock.calls[0][1]).toMatchObject({
      name: "Costs",
      description: "Updated",
    });
  });

  it("duplicates a dashboard with fresh section and widget ids and opens the copy", async () => {
    const post = vi.spyOn(api, "post").mockResolvedValue({
      headers: { location: "/v1/private/dashboards/d2" },
    });
    const dashboard = {
      id: "d1",
      name: "Overview",
      description: "",
      config: {
        version: 1,
        sections: [
          {
            id: "s1",
            title: "Spend",
            widgets: [
              { id: "w1", type: "text_markdown", title: "Notes", config: {} },
            ],
            layout: [{ i: "w1", x: 0, y: 0, w: 2, h: 2 }],
          },
        ],
        lastModified: 0,
        config: {},
      },
    } as unknown as Dashboard;

    renderDialog({ mode: "clone", dashboard });

    expect(screen.getByPlaceholderText("Dashboard name")).toHaveValue(
      "Overview (Copy)",
    );
    fireEvent.click(
      screen.getByRole("button", { name: "Duplicate dashboard" }),
    );

    await waitFor(() => expect(navigate).toHaveBeenCalled());
    expect(post.mock.calls[0][0]).toContain("/dashboards");
    const sent = post.mock.calls[0][1] as {
      name: string;
      scope: string;
      config: { sections: { id: string; widgets: { id: string }[] }[] };
    };
    expect(sent.name).toBe("Overview (Copy)");
    expect(sent.scope).toBe("workspace");
    expect(sent.config.sections[0].id).not.toBe("s1");
    expect(sent.config.sections[0].widgets[0].id).not.toBe("w1");
    expect(navigate).toHaveBeenCalledWith({
      to: "/$workspaceName/dashboards/$dashboardId",
      params: { workspaceName: "ws", dashboardId: "d2" },
    });
  });

  it("says the name already exists on a conflict and stays open", async () => {
    vi.spyOn(api, "post").mockRejectedValue(
      Object.assign(new Error("Conflict"), {
        isAxiosError: true,
        response: { status: 409, data: { message: "Conflict" } },
      }),
    );
    const setOpen = vi.fn();

    renderDialog({ projectId: "p1", setOpen });
    fillAndSubmit("Costs", "", "Create dashboard");

    expect(
      await screen.findByText("This name already exists"),
    ).toBeInTheDocument();
    expect(setOpen).not.toHaveBeenCalledWith(false);
    expect(navigate).not.toHaveBeenCalled();
  });

  it("rejects a name of only spaces before saving", async () => {
    const post = vi.spyOn(api, "post");

    renderDialog({});
    fillAndSubmit("   ", "", "Create dashboard");

    expect(await screen.findByText("Name is required")).toBeInTheDocument();
    expect(post).not.toHaveBeenCalled();
  });
});

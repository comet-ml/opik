import { describe, it, expect, beforeEach, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import PendingInvites from "./PendingInvites";

const hooks = vi.hoisted(() => ({
  usePendingWorkspaceInvites: vi.fn(),
  accept: vi.fn(),
  decline: vi.fn(),
}));

vi.mock("@/plugins/comet/api/usePendingWorkspaceInvites", () => ({
  default: hooks.usePendingWorkspaceInvites,
  useAcceptWorkspaceInviteMutation: () => ({
    mutate: hooks.accept,
    isPending: false,
  }),
  useDeclineWorkspaceInviteMutation: () => ({
    mutate: hooks.decline,
    isPending: false,
  }),
}));

const invite = {
  workspaceCode: "code-1",
  workspaceName: "research",
  organizationName: "Acme",
  invitedBy: "alice",
};

describe("PendingInvites", () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it("renders nothing when there are no pending invites", () => {
    hooks.usePendingWorkspaceInvites.mockReturnValue({ data: [] });

    const { container } = render(<PendingInvites />);

    expect(container).toBeEmptyDOMElement();
  });

  it("accepts and declines the invite that was clicked", () => {
    hooks.usePendingWorkspaceInvites.mockReturnValue({ data: [invite] });

    render(<PendingInvites />);
    fireEvent.click(screen.getByText("Invites (1)"));

    fireEvent.click(screen.getByText("Accept"));
    expect(hooks.accept).toHaveBeenCalledWith(invite);

    fireEvent.click(screen.getByText("Decline"));
    expect(hooks.decline).toHaveBeenCalledWith(invite);
  });
});

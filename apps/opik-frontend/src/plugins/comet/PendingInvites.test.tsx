import type { ReactNode } from "react";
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
vi.mock("@/shared/TooltipWrapper/TooltipWrapper", () => ({
  default: ({ children }: { children: ReactNode }) => children,
}));

const invite = {
  workspaceCode: "code-1",
  workspaceName: "research",
  organizationName: "Acme",
  invitedBy: "alice",
};
const nextInvite = {
  workspaceCode: "code-2",
  workspaceName: "ads-ranking",
  invitedBy: "bob",
};

const givenInvites = (invites: object[]) =>
  hooks.usePendingWorkspaceInvites.mockReturnValue({ data: invites });

const openInvites = (count: number) =>
  fireEvent.click(screen.getByLabelText(`Workspace invites (${count})`));

describe("PendingInvites", () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it("renders nothing when there are no pending invites", () => {
    givenInvites([]);

    const { container } = render(<PendingInvites />);

    expect(container).toBeEmptyDOMElement();
  });

  it("accepts and declines the invite on show", () => {
    givenInvites([invite]);

    render(<PendingInvites />);
    openInvites(1);

    expect(
      screen.getByText("Join the research workspace?"),
    ).toBeInTheDocument();
    expect(screen.queryByText("1 of 1")).not.toBeInTheDocument();

    fireEvent.click(screen.getByText("Accept"));
    expect(hooks.accept).toHaveBeenCalledWith(invite);

    fireEvent.click(screen.getByText("Decline"));
    expect(hooks.decline).toHaveBeenCalledWith(invite);
  });

  it("asks about one invite at a time and moves on to the next", () => {
    givenInvites([invite, nextInvite]);

    const { rerender } = render(<PendingInvites />);
    openInvites(2);

    expect(screen.getByText("1 of 2")).toBeInTheDocument();
    expect(
      screen.queryByText("Join the ads-ranking workspace?"),
    ).not.toBeInTheDocument();

    givenInvites([nextInvite]);
    rerender(<PendingInvites />);

    expect(
      screen.getByText("Join the ads-ranking workspace?"),
    ).toBeInTheDocument();
  });

  it("stays closed when a new invite arrives after the last one was answered", () => {
    givenInvites([invite]);

    const { rerender } = render(<PendingInvites />);
    openInvites(1);

    givenInvites([]);
    rerender(<PendingInvites />);
    givenInvites([nextInvite]);
    rerender(<PendingInvites />);

    expect(screen.getByLabelText("Workspace invites (1)")).toBeInTheDocument();
    expect(
      screen.queryByText("Join the ads-ranking workspace?"),
    ).not.toBeInTheDocument();
  });
});

import { Button } from "@/ui/button";
import {
  PendingWorkspaceInvite,
  useAcceptWorkspaceInviteMutation,
  useDeclineWorkspaceInviteMutation,
} from "@/plugins/comet/api/usePendingWorkspaceInvites";

type PendingInviteProps = {
  invite: PendingWorkspaceInvite;
};

export const PendingInviteMessage = ({ invite }: PendingInviteProps) => (
  <>
    <b>{invite.invitedBy}</b> invited you to the <b>{invite.workspaceName}</b>{" "}
    workspace
    {invite.organizationName && (
      <>
        {" "}
        in <b>{invite.organizationName}</b>
      </>
    )}
    .
  </>
);

export const PendingInviteActions = ({ invite }: PendingInviteProps) => {
  const acceptMutation = useAcceptWorkspaceInviteMutation();
  const declineMutation = useDeclineWorkspaceInviteMutation();
  const isBusy = acceptMutation.isPending || declineMutation.isPending;

  return (
    <>
      {/* declining deletes the invite */}
      <Button
        variant="destructive"
        disabled={isBusy}
        onClick={() => declineMutation.mutate(invite)}
      >
        Decline
      </Button>
      <Button disabled={isBusy} onClick={() => acceptMutation.mutate(invite)}>
        Accept
      </Button>
    </>
  );
};

// the whole question, for a page that has no dialog to put it in
export const PendingInviteQuestion = ({ invite }: PendingInviteProps) => (
  <>
    <div className="comet-title-m">
      Join the {invite.workspaceName} workspace?
    </div>
    <div className="comet-body text-muted-slate">
      <PendingInviteMessage invite={invite} />
    </div>
    <div className="flex gap-2">
      <PendingInviteActions invite={invite} />
    </div>
  </>
);

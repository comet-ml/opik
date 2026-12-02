import { useState } from "react";
import { Button } from "@/ui/button";
import { Dialog, DialogContent, DialogHeader, DialogTitle } from "@/ui/dialog";
import usePendingWorkspaceInvites, {
  useAcceptWorkspaceInviteMutation,
  useDeclineWorkspaceInviteMutation,
} from "@/plugins/comet/api/usePendingWorkspaceInvites";

const PendingInvites = () => {
  const [open, setOpen] = useState(false);
  const { data: invites = [] } = usePendingWorkspaceInvites();
  const acceptMutation = useAcceptWorkspaceInviteMutation();
  const declineMutation = useDeclineWorkspaceInviteMutation();
  const isBusy = acceptMutation.isPending || declineMutation.isPending;

  if (!invites.length) {
    return null;
  }

  return (
    <>
      <Button variant="outline" size="sm" onClick={() => setOpen(true)}>
        <span>{`Invites (${invites.length})`}</span>
      </Button>
      <Dialog open={open} onOpenChange={setOpen}>
        <DialogContent className="max-w-lg sm:max-w-[560px]">
          <DialogHeader>
            <DialogTitle>Workspace invites</DialogTitle>
          </DialogHeader>
          <ul className="flex flex-col gap-4">
            {invites.map((invite) => (
              <li
                key={invite.workspaceCode}
                className="flex items-center justify-between gap-4"
              >
                <span className="comet-body-s break-words">
                  <b>{invite.invitedBy}</b> invited you to the{" "}
                  <b>{invite.workspaceName}</b> workspace
                  {invite.organizationName && (
                    <>
                      {" "}
                      in the <b>{invite.organizationName}</b> organization
                    </>
                  )}
                </span>
                <span className="flex shrink-0 gap-2">
                  <Button
                    variant="outline"
                    size="sm"
                    disabled={isBusy}
                    onClick={() => declineMutation.mutate(invite)}
                  >
                    Decline
                  </Button>
                  <Button
                    size="sm"
                    disabled={isBusy}
                    onClick={() => acceptMutation.mutate(invite)}
                  >
                    Accept
                  </Button>
                </span>
              </li>
            ))}
          </ul>
        </DialogContent>
      </Dialog>
    </>
  );
};

export default PendingInvites;

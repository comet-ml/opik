import { useEffect, useState } from "react";
import { Mail } from "lucide-react";
import { Button } from "@/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/ui/dialog";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import usePendingWorkspaceInvites from "@/plugins/comet/api/usePendingWorkspaceInvites";
import {
  PendingInviteActions,
  PendingInviteMessage,
} from "@/plugins/comet/PendingInviteAnswer";

const PendingInvites = () => {
  const [open, setOpen] = useState(false);
  const { data: invites = [] } = usePendingWorkspaceInvites();

  // the list also empties without a click here (answered elsewhere, cancelled by the admin): without
  // this the dialog would open by itself when the next invite arrives
  useEffect(() => {
    if (!invites.length) setOpen(false);
  }, [invites.length]);

  if (!invites.length) {
    return null;
  }

  // one invite at a time: answering it brings up the next one
  const invite = invites[0];

  return (
    <>
      <TooltipWrapper content={`Workspace invites (${invites.length})`}>
        <Button
          variant="ghost"
          size="icon-xs"
          className="relative mr-2"
          aria-label={`Workspace invites (${invites.length})`}
          onClick={() => setOpen(true)}
        >
          <Mail />
          <span className="absolute -right-0.5 -top-0.5 flex size-3.5 items-center justify-center rounded-full bg-primary text-[9px] leading-none text-primary-foreground">
            {invites.length}
          </span>
        </Button>
      </TooltipWrapper>
      <Dialog open={open} onOpenChange={setOpen}>
        <DialogContent className="max-w-lg sm:max-w-[560px]">
          <DialogHeader>
            <DialogTitle>
              Join the {invite.workspaceName} workspace?
            </DialogTitle>
            <DialogDescription>
              <PendingInviteMessage invite={invite} />
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            {invites.length > 1 && (
              <span className="comet-body-s mr-auto self-center text-muted-slate">
                1 of {invites.length}
              </span>
            )}
            <PendingInviteActions invite={invite} />
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </>
  );
};

export default PendingInvites;

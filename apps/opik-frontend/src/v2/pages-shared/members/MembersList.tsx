import { useState } from "react";
import { Loader2, Trash, X } from "lucide-react";
import { Button } from "@/ui/button";
import { Input } from "@/ui/input";
import { Skeleton } from "@/ui/skeleton";
import { useToast } from "@/ui/use-toast";
import ConfirmDialog from "@/shared/ConfirmDialog/ConfirmDialog";
import DisabledTooltip from "@/shared/DisabledTooltip/DisabledTooltip";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import useMembersList from "@/api/members/useMembersList";
import useMemberDelete from "@/api/members/useMemberDelete";
import { formatCost } from "@/lib/money";

type MembersListProps = { canDelete: boolean };

const MembersList = ({ canDelete }: MembersListProps) => {
  const [search, setSearch] = useState("");
  const [memberId, setMemberId] = useState<string | null>(null);
  const { data, isPending, isError, refetch } = useMembersList({ search });
  const { mutate, isPending: isDeleting } = useMemberDelete();
  const { toast } = useToast();
  const members = data?.content ?? [];

  const handleDelete = () => {
    if (!memberId) return;
    mutate(
      { id: memberId },
      {
        onError: () =>
          toast({
            description: "Couldn't delete the member. Try again.",
            variant: "destructive",
          }),
      },
    );
  };

  if (isError)
    return (
      <div className="comet-body-s flex items-center gap-2">
        Couldn&apos;t load the members.
        <Button variant="outline" size="sm" onClick={() => refetch()}>
          Try again
        </Button>
      </div>
    );

  return (
    <div className="flex flex-col gap-2">
      <div className="flex items-center gap-2">
        <Input
          value={search}
          placeholder="Search by name"
          onChange={(event) => setSearch(event.target.value)}
        />
        <TooltipWrapper content="Clear search">
          <Button
            variant="ghost"
            size="icon-sm"
            aria-label="Clear search"
            onClick={() => setSearch("")}
          >
            <X />
          </Button>
        </TooltipWrapper>
      </div>
      {isPending && (
        <>
          <Skeleton className="h-8 w-full" />
          <Skeleton className="h-8 w-full" />
        </>
      )}
      {!isPending && members.length === 0 && (
        <p className="comet-body-s text-muted-slate">No members found</p>
      )}
      {members.map((member) => (
        <div key={member.id} className="flex items-center gap-4">
          <span className="comet-body-s w-48 truncate" title={member.name}>
            {member.name}
          </span>
          <span className="comet-body-s">{formatCost(member.cost)}</span>
          <span className="comet-body-s">{member.share.toFixed(1)}%</span>
          <DisabledTooltip
            disabled={!canDelete}
            message="Only an admin can delete members"
          >
            <Button
              variant="ghost"
              size="sm"
              disabled={!canDelete || isDeleting}
              onClick={() => setMemberId(member.id)}
            >
              {isDeleting ? (
                <Loader2 className="mr-1 animate-spin" />
              ) : (
                <Trash className="mr-1" />
              )}
              Delete member
            </Button>
          </DisabledTooltip>
        </div>
      ))}
      <ConfirmDialog
        open={Boolean(memberId)}
        setOpen={() => setMemberId(null)}
        onConfirm={handleDelete}
        title="Delete member"
        description="This deletes the member and their API keys for good."
        confirmText="Delete member"
        confirmButtonVariant="destructive"
      />
    </div>
  );
};

export default MembersList;

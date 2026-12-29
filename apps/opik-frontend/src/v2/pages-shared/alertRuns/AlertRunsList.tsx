import { RotateCw, X } from "lucide-react";
import { Button } from "@/ui/button";
import useAlertRunsList from "@/api/alerts/useAlertRunsList";
import useAlertRunDelete from "@/api/alerts/useAlertRunDelete";

type AlertRunsListProps = { alertId: string };

const AlertRunsList = ({ alertId }: AlertRunsListProps) => {
  const { data, isPending, refetch } = useAlertRunsList({ alertId });
  const { mutate: deleteRun, isPending: isDeleting } = useAlertRunDelete();
  const runs = data?.content ?? [];

  if (isPending) return null;

  return (
    <div className="flex flex-col gap-2">
      <div className="flex items-center justify-between">
        <h3 className="comet-body-s-accented">Alert Run History</h3>
        <Button variant="ghost" size="icon-sm" onClick={() => refetch()}>
          <RotateCw />
        </Button>
      </div>
      {runs.length === 0 && (
        <p className="comet-body-s text-muted-slate">No alert runs yet</p>
      )}
      {runs.map((run) => (
        <div key={run.id} className="flex items-center gap-4">
          <span className="comet-body-s w-48 truncate">{run.name}</span>
          <span className="comet-body-s">${run.cost.toFixed(2)}</span>
          <Button
            variant="ghost"
            size="sm"
            disabled={isDeleting}
            onClick={() => deleteRun({ id: run.id })}
          >
            <X className="mr-1" />
            Delete run
          </Button>
        </div>
      ))}
    </div>
  );
};

export default AlertRunsList;

import React from "react";
import { Check, History } from "lucide-react";

import {
  DropdownMenuItem,
  DropdownMenuSub,
  DropdownMenuSubContent,
  DropdownMenuSubTrigger,
} from "@/ui/dropdown-menu";
import { Spinner } from "@/ui/spinner";
import useViewVersionsList from "@/api/views/useViewVersionsList";
import { formatDate } from "@/lib/date";
import { cn } from "@/lib/utils";

const MAX_VERSIONS = 100;

type ViewVersionListProps = {
  viewId: string;
  version: number;
  onSelect: (version: number) => void;
};

const ViewVersionList: React.FunctionComponent<ViewVersionListProps> = ({
  viewId,
  version,
  onSelect,
}) => {
  const { data, isPending, error } = useViewVersionsList({
    viewId,
    page: 1,
    size: MAX_VERSIONS,
  });

  if (isPending) {
    return (
      <div className="flex justify-center p-2">
        <Spinner size="small" />
      </div>
    );
  }

  if (error || !data) {
    return (
      <div className="comet-body-s p-2 text-muted-slate">
        Versions failed to load
      </div>
    );
  }

  return (
    <>
      {data.content.map((item) => {
        const pinned = item.version === version;
        return (
          <DropdownMenuItem
            key={item.version}
            disabled={pinned}
            onClick={(e) => {
              e.stopPropagation();
              onSelect(item.version);
            }}
            className="flex items-start gap-2"
          >
            <Check className={cn("mt-0.5 size-4", !pinned && "invisible")} />
            <div className="flex min-w-0 flex-col">
              <span className="comet-body-s-accented">
                Version {item.version}
              </span>
              <span className="comet-body-xs text-light-slate">
                {formatDate(item.created_at)} · {item.author}
              </span>
              {item.summary && (
                <span className="comet-body-xs truncate text-muted-slate">
                  {item.summary}
                </span>
              )}
            </div>
          </DropdownMenuItem>
        );
      })}
      {data.total > data.content.length && (
        <div className="comet-body-xs p-2 text-light-slate">
          Showing the {data.content.length} most recent versions
        </div>
      )}
    </>
  );
};

type ViewVersionHistoryProps = {
  viewId: string;
  version: number;
  onSelect: (version: number) => void;
};

const ViewVersionHistory: React.FunctionComponent<ViewVersionHistoryProps> = (
  props,
) => (
  <DropdownMenuSub>
    <DropdownMenuSubTrigger>
      <History className="mr-2 size-4" />
      Version history
    </DropdownMenuSubTrigger>
    <DropdownMenuSubContent className="max-h-80 w-72 overflow-y-auto">
      <ViewVersionList {...props} />
    </DropdownMenuSubContent>
  </DropdownMenuSub>
);

export default ViewVersionHistory;

import React, { useMemo } from "react";
import { Link } from "@tanstack/react-router";
import { ArrowUpRight } from "lucide-react";
import { Filters } from "@/types/filters";
import { useActiveProjectId, useActiveWorkspaceName } from "@/store/AppStore";
import { cn } from "@/lib/utils";
import { buildTopicLogsSearch } from "@/v2/pages/TopicsPage/helpers/topicFilter";

type TopicsLogsLinkProps = {
  // Without filters the link opens all the project's traces in the window.
  filters?: Filters;
  onClick?: () => void;
  className?: string;
  children: React.ReactNode;
};

const TopicsLogsLink: React.FC<TopicsLogsLinkProps> = ({
  filters,
  onClick,
  className,
  children,
}) => {
  const projectId = useActiveProjectId() ?? "";
  const workspaceName = useActiveWorkspaceName();
  const search = useMemo(() => buildTopicLogsSearch(filters), [filters]);

  return (
    <Link
      to="/$workspaceName/projects/$projectId/logs"
      params={{ workspaceName, projectId }}
      search={search}
      onClick={onClick}
      className={cn(
        "comet-body-xs flex h-6 items-center gap-0.5 rounded-sm text-foreground outline-none hover:underline focus-visible:ring-2 focus-visible:ring-ring",
        className,
      )}
    >
      <span>{children}</span>
      <ArrowUpRight className="size-3" />
    </Link>
  );
};

export default TopicsLogsLink;

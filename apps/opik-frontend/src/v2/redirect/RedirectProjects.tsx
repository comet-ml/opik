import React, { useEffect } from "react";
import Loader from "@/shared/Loader/Loader";
import { StringParam, useQueryParams } from "use-query-params";
import { validate as isUuid } from "uuid";
import useAppStore from "@/store/AppStore";
import { Link, Navigate, useNavigate } from "@tanstack/react-router";
import useProjectByName from "@/api/projects/useProjectByName";
import NoData from "@/shared/NoData/NoData";
import { Button } from "@/ui/button";

// A link to a trace opens it in the project's Logs; any other link opens the home page.
const getProjectTarget = (traceId?: string) =>
  traceId
    ? {
        to: "/$workspaceName/projects/$projectId/logs",
        search: { trace: traceId },
      }
    : { to: "/$workspaceName/projects/$projectId/home" };

const RedirectProjects = () => {
  const [query] = useQueryParams({
    id: StringParam,
    name: StringParam,
    trace: StringParam,
  });
  const traceId = query.trace && isUuid(query.trace) ? query.trace : undefined;

  const navigate = useNavigate();
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);

  const { data: projectByName, isPending: isPendingProjectByName } =
    useProjectByName(
      { projectName: query.name || "" },
      { enabled: !!query.name && !query.id },
    );

  useEffect(() => {
    if (projectByName?.id) {
      navigate({
        ...getProjectTarget(traceId),
        params: {
          projectId: projectByName.id,
          workspaceName,
        },
      });
    }
  }, [projectByName?.id, traceId, workspaceName, navigate]);

  if (query.id) {
    return (
      <Navigate
        {...getProjectTarget(traceId)}
        params={{ workspaceName, projectId: query.id }}
      />
    );
  }

  if (!isPendingProjectByName && !projectByName) {
    return (
      <NoData
        icon={<div className="comet-title-m mb-1 text-foreground">404</div>}
        title="This project could not be found"
        message="The project you’re looking for doesn’t exist or has been deleted."
      >
        <div className="pt-5">
          <Link to="/$workspaceName/home" params={{ workspaceName }}>
            <Button>Back to Home</Button>
          </Link>
        </div>
      </NoData>
    );
  }

  if (!query.id && !query.name) {
    return <NoData message="No project params set" />;
  }

  return <Loader />;
};

export default RedirectProjects;

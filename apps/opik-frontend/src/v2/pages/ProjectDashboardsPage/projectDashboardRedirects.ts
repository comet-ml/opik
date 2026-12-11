import { redirect } from "@tanstack/react-router";
import omit from "lodash/omit";
import { isTemplateId } from "@/lib/dashboard/utils";

type ProjectParams = { workspaceName: string; projectId: string };

export const redirectLegacyDashboardLink = ({
  params,
  search,
}: {
  params: ProjectParams;
  search: Record<string, unknown>;
}) => {
  const dashboardId = search.dashboardId;
  if (typeof dashboardId !== "string" || !dashboardId) return;
  throw redirect({
    to: "/$workspaceName/projects/$projectId/dashboards/$dashboardId",
    params: { ...params, dashboardId },
    search: omit(search, "dashboardId"),
    replace: true,
  });
};

export const redirectOldTemplateLink = ({
  params,
}: {
  params: ProjectParams & { dashboardId: string };
}) => {
  if (!isTemplateId(params.dashboardId)) return;
  throw redirect({
    to: "/$workspaceName/projects/$projectId/dashboards",
    params: {
      workspaceName: params.workspaceName,
      projectId: params.projectId,
    },
    replace: true,
  });
};

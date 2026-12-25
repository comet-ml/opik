import { QueryFunctionContext, useQuery } from "@tanstack/react-query";
import api, { QueryConfig } from "./api";
import { ORGANIZATION_ROLE_TYPE, Workspace } from "./types";
import useOrganizations from "./useOrganizations";

const getAllUserWorkspaces = async (
  { signal }: QueryFunctionContext,
  { organizationIds }: { organizationIds?: string[] } = {},
) => {
  const workspacesPromises = organizationIds?.map((organizationId) => {
    return api
      .get<Workspace[]>(`/workspaces`, {
        signal,
        params: { organizationId, withoutExtendedData: true },
      })
      .then(({ data }) => data);
  });

  return (await Promise.all(workspacesPromises || [])).flat();
};

const ORGANIZATION_WIDE_ROLES = [
  ORGANIZATION_ROLE_TYPE.admin,
  ORGANIZATION_ROLE_TYPE.auditor,
];

// the workspaces of all organizations where a user's role reaches every workspace
// (admins, and auditors who read every workspace without being members)
// we can't take all organizations because it throws 403 error
export default function useOrganizationWideWorkspaces(
  options?: QueryConfig<Workspace[]> & { enabled?: boolean },
) {
  const { data: organizations } = useOrganizations({
    enabled: options?.enabled,
  });

  const organizationIds = organizations
    ?.filter((organization) =>
      ORGANIZATION_WIDE_ROLES.includes(organization.role),
    )
    .map((organization) => organization.id);

  return useQuery({
    queryKey: ["user-organization-wide-workspaces", { organizationIds }],
    queryFn: (context) =>
      getAllUserWorkspaces(context, {
        organizationIds,
      }),
    ...options,
    enabled: options?.enabled && !!organizations,
  });
}

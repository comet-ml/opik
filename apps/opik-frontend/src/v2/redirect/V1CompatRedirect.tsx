import { useEffect } from "react";
import { useNavigate, useParams, useLocation } from "@tanstack/react-router";
import {
  useActiveWorkspaceName,
  useActiveProjectId,
  useIsProjectLoading,
} from "@/store/AppStore";
import Loader from "@/shared/Loader/Loader";

export type V1CompatRedirectProps = {
  toPath: string;
  projectId?: string;
};

const V1CompatRedirect = ({ toPath, projectId }: V1CompatRedirectProps) => {
  const workspaceName = useActiveWorkspaceName();
  const activeProjectId = useActiveProjectId();
  const isLoading = useIsProjectLoading();
  const navigate = useNavigate();
  const params = useParams({ strict: false });
  const location = useLocation();
  const splat = (params as Record<string, string>)["_splat"] ?? "";

  const targetProjectId = projectId ?? activeProjectId;

  useEffect(() => {
    if (isLoading) return;

    if (targetProjectId) {
      const suffix = splat ? `/${splat}` : "";
      // Workspace and project go in as params: TanStack strips the basepath
      // from `to` with an unbounded prefix replace, so a literal
      // "/opik-testing/..." under basepath "/opik" would become "/-testing/...".
      navigate({
        to: `/$workspaceName/projects/$projectId${toPath}${suffix}`,
        params: { workspaceName, projectId: targetProjectId },
        search: location.search as Record<string, unknown>,
        replace: true,
      });
    } else {
      navigate({
        to: "/$workspaceName/projects",
        params: { workspaceName },
        replace: true,
      });
    }
  }, [
    targetProjectId,
    isLoading,
    workspaceName,
    toPath,
    splat,
    navigate,
    location.search,
  ]);

  return <Loader />;
};

export default V1CompatRedirect;

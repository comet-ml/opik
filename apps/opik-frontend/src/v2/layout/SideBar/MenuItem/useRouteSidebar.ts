import { useRouter } from "@tanstack/react-router";

import { useActiveProjectId } from "@/store/AppStore";
import { usePermissions } from "@/contexts/PermissionsContext";
import { RouteSidebar } from "@/types/sidebar";

const useRouteSidebar = (path?: string) => {
  const router = useRouter();
  const activeProjectId = useActiveProjectId();
  const { permissions } = usePermissions();

  const sidebar: RouteSidebar | undefined = path
    ? Object.values(router.routesById).find((route) => route.fullPath === path)
        ?.options.staticData?.sidebar
    : undefined;

  const projectId =
    path?.includes("$projectId") && activeProjectId
      ? activeProjectId
      : undefined;

  const action =
    sidebar?.action &&
    (!sidebar.action.permission || permissions[sidebar.action.permission])
      ? sidebar.action
      : undefined;

  return { pinned: sidebar?.pinned, action, projectId };
};

export default useRouteSidebar;

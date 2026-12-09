import { ComponentType } from "react";
import { Permissions } from "@/types/permissions";

export type RouteSidebarLink = {
  path: string;
  params?: Record<string, string>;
  search?: Record<string, string>;
};

export type RouteSidebarPinnedItem = {
  id: string;
  name: string;
};

export type RouteSidebarPinned = {
  entityType: string;
  useItems: (ids: string[]) => RouteSidebarPinnedItem[];
  getLink: (id: string) => RouteSidebarLink;
};

export type RouteSidebarDialogProps = {
  open: boolean;
  setOpen: (open: boolean) => void;
  projectId?: string;
};

export type RouteSidebarAction = {
  label: string;
  permission?: keyof Permissions;
  Dialog: ComponentType<RouteSidebarDialogProps>;
};

export type RouteSidebar = {
  action?: RouteSidebarAction;
  pinned?: RouteSidebarPinned;
};

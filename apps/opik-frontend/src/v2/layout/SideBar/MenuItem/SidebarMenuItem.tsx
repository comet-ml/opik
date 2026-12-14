import React, { MouseEventHandler, useState } from "react";
import { Link } from "@tanstack/react-router";

import { cn } from "@/lib/utils";
import TooltipWrapper from "@/shared/TooltipWrapper/TooltipWrapper";
import { useActiveWorkspaceName, useActiveProjectId } from "@/store/AppStore";
import { FeatureToggleKeys } from "@/types/feature-toggles";
import { useIsFeatureEnabled } from "@/contexts/feature-toggles-provider";
import PinnedMenuSubItems from "@/v2/layout/SideBar/MenuItem/PinnedMenuSubItems";
import PinnedItemsLoader from "@/v2/layout/SideBar/MenuItem/PinnedItemsLoader";
import SidebarActionButton from "@/v2/layout/SideBar/MenuItem/SidebarActionButton";
import CollapsedMenuPopover from "@/v2/layout/SideBar/MenuItem/CollapsedMenuPopover";
import useRouteSidebar from "@/v2/layout/SideBar/MenuItem/useRouteSidebar";

export enum MENU_ITEM_TYPE {
  link = "link",
  router = "router",
  button = "button",
}

export type MenuItem = {
  id: string;
  path?: string;
  type: MENU_ITEM_TYPE;
  icon: React.ComponentType<{ className?: string }>;
  label: string | React.ReactElement;
  disabled?: boolean;
  muted?: boolean;
  exact?: boolean;
  featureFlag?: FeatureToggleKeys;
  onClick?: MouseEventHandler<HTMLButtonElement>;
  badge?: React.ComponentType<{ collapsed: boolean }>;
};

export type MenuItemGroup = {
  id: string;
  label?: string;
  items: MenuItem[];
};

interface SidebarMenuItemProps {
  item: MenuItem;
  expanded: boolean;
}

const SidebarMenuItem: React.FunctionComponent<SidebarMenuItemProps> = ({
  item,
  expanded,
}) => {
  const workspaceName = useActiveWorkspaceName();
  const activeProjectId = useActiveProjectId();
  const isFeatureEnabled = useIsFeatureEnabled(item.featureFlag!);
  const { pinned, action, projectId } = useRouteSidebar(item.path);
  const [dialogOpen, setDialogOpen] = useState(false);
  const [dialogKey, setDialogKey] = useState(0);

  if (item.featureFlag && !isFeatureEnabled) {
    return null;
  }

  const content = (
    <>
      <item.icon
        className={cn(
          "size-3.5 shrink-0 group-data-[status=active]:text-primary",
          expanded
            ? item.muted
              ? "text-muted-slate"
              : "text-light-slate"
            : item.muted
              ? "text-light-slate"
              : "text-foreground",
        )}
      />
      {expanded && <div className="grow truncate">{item.label}</div>}
      {item.badge && <item.badge collapsed={!expanded} />}
    </>
  );

  const openDialog = () => {
    setDialogKey((key) => key + 1);
    setDialogOpen(true);
  };

  const dialog = action && (
    <action.Dialog
      key={dialogKey}
      open={dialogOpen}
      setOpen={setDialogOpen}
      projectId={projectId}
    />
  );

  const linkClasses = cn(
    "comet-body-xs group relative flex items-center gap-1.5 rounded-md hover:bg-primary-foreground data-[status=active]:bg-primary-100 data-[status=active]:text-primary",
    item.muted ? "text-muted-slate" : "text-foreground",
    expanded ? "h-6 w-full px-1.5" : "size-6 justify-center",
    expanded && action && "pr-6",
  );

  if (item.disabled) {
    return (
      <li className="flex">
        <span
          className={cn(linkClasses, "cursor-not-allowed opacity-50")}
          aria-disabled="true"
        >
          {content}
        </span>
      </li>
    );
  }

  let itemElement: React.ReactElement | null = null;

  if (item.type === MENU_ITEM_TYPE.router && item.path) {
    const params: Record<string, string> = { workspaceName };
    if (activeProjectId) {
      params.projectId = activeProjectId;
    }
    itemElement = (
      <li className="relative flex flex-col">
        <Link
          to={item.path}
          params={params}
          activeOptions={{ exact: item.exact ?? false }}
          className={cn(linkClasses, "peer")}
        >
          {content}
        </Link>
        {expanded && action && (
          <div className="absolute right-1.5 top-[5px] flex opacity-0 focus-within:opacity-100 hover:opacity-100 peer-hover:opacity-100 peer-focus-visible:opacity-100">
            <SidebarActionButton label={action.label} onClick={openDialog} />
          </div>
        )}
        {expanded && pinned && (
          <PinnedMenuSubItems pinned={pinned} projectId={projectId} guide />
        )}
      </li>
    );
  } else if (item.type === MENU_ITEM_TYPE.link && item.path) {
    itemElement = (
      <li className="flex">
        <a
          href={item.path}
          target="_blank"
          rel="noreferrer"
          className={linkClasses}
        >
          {content}
        </a>
      </li>
    );
  } else if (item.type === MENU_ITEM_TYPE.button) {
    itemElement = (
      <li className="flex">
        <button onClick={item.onClick} className={cn(linkClasses, "text-left")}>
          {content}
        </button>
      </li>
    );
  }

  if (!itemElement) return null;

  if (expanded) {
    return (
      <>
        {itemElement}
        {dialog}
      </>
    );
  }

  if (pinned || action) {
    return (
      <>
        <CollapsedMenuPopover
          label={item.label}
          pinned={pinned}
          projectId={projectId}
          action={action && { label: action.label, openDialog }}
        >
          {itemElement}
        </CollapsedMenuPopover>
        {pinned && <PinnedItemsLoader pinned={pinned} projectId={projectId} />}
        {dialog}
      </>
    );
  }

  return (
    <TooltipWrapper content={item.label} side="right" delayDuration={0}>
      {itemElement}
    </TooltipWrapper>
  );
};

export default SidebarMenuItem;

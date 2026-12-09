import React from "react";
import { useActiveWorkspaceName } from "@/store/AppStore";
import usePinnedEntities from "@/hooks/usePinnedEntities";
import { RouteSidebarPinned } from "@/types/sidebar";
import SidebarMenuSubItems from "@/v2/layout/SideBar/MenuItem/SidebarMenuSubItems";

type PinnedMenuSubItemsProps = {
  pinned: RouteSidebarPinned;
  projectId?: string;
  limit?: boolean;
  guide?: boolean;
  onSelect?: () => void;
};

const PinnedMenuSubItems: React.FC<PinnedMenuSubItemsProps> = ({
  pinned,
  projectId,
  limit,
  guide,
  onSelect,
}) => {
  const workspaceName = useActiveWorkspaceName();
  const { ids } = usePinnedEntities(pinned.entityType, projectId);
  const entities = pinned.useItems(ids);

  const items = entities.map((entity) => {
    const link = pinned.getLink(entity.id);
    return {
      id: entity.id,
      label: entity.name,
      path: link.path,
      search: link.search,
      params: {
        workspaceName,
        ...(projectId && { projectId }),
        ...link.params,
      },
    };
  });

  if (!items.length) return null;

  return (
    <SidebarMenuSubItems
      items={items}
      limit={limit}
      guide={guide}
      onSelect={onSelect}
    />
  );
};

export default PinnedMenuSubItems;

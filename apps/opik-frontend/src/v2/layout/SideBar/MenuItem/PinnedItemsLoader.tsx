import React from "react";
import usePinnedEntities from "@/hooks/usePinnedEntities";
import { RouteSidebarPinned } from "@/types/sidebar";

type PinnedItemsLoaderProps = {
  pinned: RouteSidebarPinned;
  projectId?: string;
};

const PinnedItemsLoader: React.FC<PinnedItemsLoaderProps> = ({
  pinned,
  projectId,
}) => {
  const { ids } = usePinnedEntities(pinned.entityType, projectId);
  pinned.useItems(ids);
  return null;
};

export default PinnedItemsLoader;

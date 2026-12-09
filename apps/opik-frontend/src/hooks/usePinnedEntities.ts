import { useCallback } from "react";
import useLocalStorageState from "use-local-storage-state";
import { useActiveWorkspaceName } from "@/store/AppStore";

export const getPinnedEntitiesKey = (
  entityType: string,
  workspaceName: string,
  projectId?: string,
) => ["pins", entityType, workspaceName, projectId].filter(Boolean).join(":");

const usePinnedEntities = (entityType: string, projectId?: string) => {
  const workspaceName = useActiveWorkspaceName();
  const [ids = [], setIds] = useLocalStorageState<string[]>(
    getPinnedEntitiesKey(entityType, workspaceName, projectId),
    { defaultValue: [] },
  );

  const isPinned = useCallback((id: string) => ids.includes(id), [ids]);

  const pin = useCallback(
    (id: string) =>
      setIds((prev = []) => (prev.includes(id) ? prev : [id, ...prev])),
    [setIds],
  );

  const unpin = useCallback(
    (id: string) => setIds((prev = []) => prev.filter((value) => value !== id)),
    [setIds],
  );

  return { ids, isPinned, pin, unpin };
};

export default usePinnedEntities;

import { useCallback } from "react";
import useLocalStorageState from "use-local-storage-state";
import { useActiveWorkspaceName } from "@/store/AppStore";

export const getPinnedEntitiesKey = (
  entityType: string,
  workspaceName: string,
  projectId?: string,
) => ["pins", entityType, workspaceName, projectId].filter(Boolean).join(":");

const NO_IDS: string[] = [];

const addPin = (ids: string[], id: string, limit: number) =>
  ids.includes(id) || ids.length >= limit ? ids : [id, ...ids];

const usePinnedEntities = (entityType: string, projectId?: string) => {
  const workspaceName = useActiveWorkspaceName();
  const [storedIds, setIds] = useLocalStorageState<string[]>(
    getPinnedEntitiesKey(entityType, workspaceName, projectId),
  );
  const ids = storedIds ?? NO_IDS;

  const isPinned = useCallback((id: string) => ids.includes(id), [ids]);

  const pin = useCallback(
    (id: string, limit = Infinity) =>
      setIds((prev = []) => addPin(prev, id, limit)),
    [setIds],
  );

  const unpin = useCallback(
    (id: string) => {
      if (!ids.includes(id)) return;
      setIds((prev = []) => prev.filter((value) => value !== id));
    },
    [ids, setIds],
  );

  return { ids, hasStoredPins: storedIds !== undefined, isPinned, pin, unpin };
};

export default usePinnedEntities;

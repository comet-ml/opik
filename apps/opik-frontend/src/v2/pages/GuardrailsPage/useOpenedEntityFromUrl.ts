import { useEffect, useMemo, useState } from "react";
import { UseQueryResult } from "@tanstack/react-query";
import { StringParam, useQueryParam } from "use-query-params";

import { useToast } from "@/ui/use-toast";
import { getApiErrorMessage } from "@/lib/api-error";
import { capitalizeFirstLetter } from "@/lib/utils";
import { QueryConfig } from "@/api/api";

type UseEntityById<T> = (
  id: string,
  options: QueryConfig<T>,
) => Pick<UseQueryResult<T>, "data" | "error" | "isFetching">;

type UseOpenedEntityFromUrlParams<T> = {
  param: string;
  entityName: string;
  pageItems: T[];
  isListPending: boolean;
  useById: UseEntityById<T>;
};

const useOpenedEntityFromUrl = <T extends { id: string }>({
  param,
  entityName,
  pageItems,
  isListPending,
  useById,
}: UseOpenedEntityFromUrlParams<T>) => {
  const { toast } = useToast();
  const [openedId, setOpenedId] = useQueryParam(param, StringParam, {
    updateType: "replaceIn",
  });

  const onPage = useMemo(
    () => pageItems.find((item) => item.id === openedId),
    [pageItems, openedId],
  );

  // Looked up by id only once the list has answered without it: a link to an entity on another
  // page, or filtered out, still opens, and one on this page needs no second request.
  const isLookupEnabled = Boolean(openedId) && !isListPending && !onPage;
  const {
    data: fetched,
    error: lookupError,
    isFetching: isLookupFetching,
  } = useById(openedId!, { enabled: isLookupEnabled });

  // A link to an entity that was deleted, or that failed to load, drops the id from the URL rather
  // than leaving a panel that never opens; opening the row again retries. Only the lookup that
  // just ran counts: a disabled one still reports an earlier failure for the same id, which would
  // close the entity when it is opened from the list.
  useEffect(() => {
    if (!lookupError || !isLookupEnabled || isLookupFetching) return;

    setOpenedId(undefined);
    toast({
      title: `${capitalizeFirstLetter(entityName)} could not be opened`,
      description: getApiErrorMessage(
        lookupError,
        `Failed to load the ${entityName}`,
      ),
      variant: "destructive",
    });
  }, [
    lookupError,
    isLookupEnabled,
    isLookupFetching,
    entityName,
    setOpenedId,
    toast,
  ]);

  // The last copy of the open entity seen, so the panel, and whatever is typed in it, stays while
  // a refetch moves the entity off this page and it is looked up by id.
  const latest = onPage ?? fetched;
  const [last, setLast] = useState<T>();
  useEffect(() => {
    if (latest) setLast(latest);
  }, [latest]);
  const opened = latest ?? (last?.id === openedId ? last : undefined);

  return { openedId, setOpenedId, opened };
};

export default useOpenedEntityFromUrl;

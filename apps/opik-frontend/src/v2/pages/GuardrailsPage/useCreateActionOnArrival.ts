import { useEffect } from "react";
import { StringParam, useQueryParam } from "use-query-params";

import {
  GUARDRAILS_ACTION_PARAM,
  GUARDRAILS_CREATE_ACTION,
  GUARDRAILS_DEFAULT_TAB,
  GUARDRAILS_TABS,
} from "@/v2/constants/guardrails";

/**
 * Opens a tab's create panel when the URL asks for it, and clears the ask so a reload does not
 * reopen the panel. The tab is checked, not assumed: a link that changes the tab and asks for the
 * panel in one navigation leaves the outgoing tab mounted for a frame, long enough for it to answer
 * an ask meant for the tab arriving.
 */
const useCreateActionOnArrival = (
  tab: GUARDRAILS_TABS,
  onCreate: () => void,
) => {
  const [activeTab] = useQueryParam("tab", StringParam);
  const [action, setAction] = useQueryParam(
    GUARDRAILS_ACTION_PARAM,
    StringParam,
    { updateType: "replaceIn" },
  );

  useEffect(() => {
    if (action !== GUARDRAILS_CREATE_ACTION) return;
    if ((activeTab ?? GUARDRAILS_DEFAULT_TAB) !== tab) return;

    onCreate();
    setAction(undefined);
    // `onCreate` is left out on purpose: the panel opens once per ask, not again on every new
    // function identity the caller hands over.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [action, activeTab, tab, setAction]);
};

export default useCreateActionOnArrival;

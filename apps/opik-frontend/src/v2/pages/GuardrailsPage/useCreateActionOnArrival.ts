import { useEffect } from "react";
import { StringParam, useQueryParam } from "use-query-params";

import {
  GUARDRAILS_ACTION_PARAM,
  GUARDRAILS_CREATE_ACTION,
  GUARDRAILS_DEFAULT_TAB,
  GUARDRAILS_TABS,
} from "@/v2/constants/guardrails";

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

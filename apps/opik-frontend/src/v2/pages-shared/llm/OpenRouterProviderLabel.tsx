import React from "react";

import useAppStore from "@/store/AppStore";
import useOpenRouterRegion from "@/api/provider-keys/useOpenRouterRegion";
import { getProviderTypeLabel } from "@/lib/provider";
import { PROVIDER_TYPE } from "@/types/providers";

const OpenRouterProviderLabel: React.FC = () => {
  const workspaceName = useAppStore((state) => state.activeWorkspaceName);
  const { data } = useOpenRouterRegion({ workspaceName });

  return <>{getProviderTypeLabel(PROVIDER_TYPE.OPEN_ROUTER, data?.region)}</>;
};

export default OpenRouterProviderLabel;

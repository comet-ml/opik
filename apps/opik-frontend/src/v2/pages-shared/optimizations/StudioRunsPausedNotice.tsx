import React from "react";
import { Info } from "lucide-react";

import { Alert, AlertDescription, AlertTitle } from "@/ui/alert";
import { useIsFeatureEnabled } from "@/contexts/feature-toggles-provider";
import { FeatureToggleKeys } from "@/types/feature-toggles";

type StudioRunsPausedNoticeProps = {
  className?: string;
};

const StudioRunsPausedNotice: React.FC<StudioRunsPausedNoticeProps> = ({
  className,
}) => {
  const isStudioRunsEnabled = useIsFeatureEnabled(
    FeatureToggleKeys.OPTIMIZATION_STUDIO_RUNS_ENABLED,
  );

  if (isStudioRunsEnabled) return null;

  return (
    <Alert variant="callout" size="sm" className={className}>
      <Info />
      <AlertTitle size="sm">
        Optimization Studio is temporarily limited
      </AlertTitle>
      <AlertDescription size="sm">
        New runs can&apos;t be started right now. Past runs and their results
        are still available, and optimizations you run with the SDK are not
        affected.
      </AlertDescription>
    </Alert>
  );
};

export default StudioRunsPausedNotice;

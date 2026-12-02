import React from "react";
import { ChevronsRight, Loader2 } from "lucide-react";
import { Link } from "@tanstack/react-router";

import { Button } from "@/ui/button";
import { useActiveWorkspaceName } from "@/store/AppStore";
import useDemoProject from "@/api/projects/useDemoProject";
import { OpikEvent } from "@/lib/analytics/tracking";
import { useTrackOnboardingEvent } from "@/v2/pages-shared/onboarding/useOnboardingFlow";

const ShowDemoProjectButton: React.FC = () => {
  const workspaceName = useActiveWorkspaceName();
  const trackOnboardingEvent = useTrackOnboardingEvent();
  const { data: demoProject, pollExpired } = useDemoProject({
    workspaceName,
    poll: true,
  });

  if (!demoProject) {
    if (pollExpired) {
      return null;
    }
    return (
      <Button
        variant="link"
        disabled
        className="comet-body-s ml-auto px-0 text-muted-slate"
        id="onboarding-step2-show-demo"
        data-fs-element="onboarding-step2-show-demo"
      >
        <Loader2 className="mr-1.5 size-3.5 animate-spin" />
        Generating demo data…
      </Button>
    );
  }

  return (
    <Button
      variant="link"
      asChild
      className="comet-body-s ml-auto px-0 text-muted-slate"
      id="onboarding-step2-show-demo"
      data-fs-element="onboarding-step2-show-demo"
    >
      <Link
        to="/$workspaceName/projects/$projectId/logs"
        params={{
          workspaceName,
          projectId: demoProject.id,
        }}
        onClick={() =>
          trackOnboardingEvent(OpikEvent.ONBOARDING_DEMO_PROJECT_CLICKED)
        }
      >
        Show me a demo project
        <ChevronsRight className="size-3.5" />
      </Link>
    </Button>
  );
};

export default ShowDemoProjectButton;

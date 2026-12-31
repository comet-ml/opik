import React from "react";
import CodeHighlighter from "@/shared/CodeHighlighter/CodeHighlighter";
import TimelineStep from "@/shared/TimelineStep/TimelineStep";
import { SUPPORTED_LANGUAGE } from "@/constants/codeLanguage";
import { SNIPPET_PROJECT_NAME } from "@/constants/shared";
import { OpikEvent } from "@/lib/analytics/tracking";
import { Button } from "@/ui/button";
import {
  Dialog,
  DialogAutoScrollBody,
  DialogContent,
  DialogHeader,
  DialogTitle,
  DialogTrigger,
} from "@/ui/dialog";
import { useIntegrationExplorer } from "@/v2/pages-shared/onboarding/IntegrationExplorer/IntegrationExplorerContext";
import { useTrackOnboardingEvent } from "@/v2/pages-shared/onboarding/useOnboardingFlow";

const EXAMPLE_ID = "first-trace-example";
const FILE = "first_trace.py";

// It needs no model key, so it works for everybody.
const CODE = `import opik


@opik.track(project_name="${SNIPPET_PROJECT_NAME}")
def my_agent(question):
    return "It shows what my app does."


my_agent("What is Opik?")
opik.flush_tracker()`;

const FirstTraceExampleDialog: React.FC = () => {
  const { source } = useIntegrationExplorer();
  const trackOnboardingEvent = useTrackOnboardingEvent();

  return (
    <Dialog
      onOpenChange={(open) => {
        if (open) {
          trackOnboardingEvent(OpikEvent.ONBOARDING_INTEGRATION_OPENED, {
            integration: EXAMPLE_ID,
            source,
          });
        }
      }}
    >
      <DialogTrigger asChild>
        <Button variant="outline" size="sm">
          Run an example
        </Button>
      </DialogTrigger>
      <DialogContent className="max-w-2xl">
        <DialogHeader>
          <DialogTitle>Run an example</DialogTitle>
        </DialogHeader>
        <DialogAutoScrollBody className="border-0">
          <TimelineStep number={1}>
            <div className="flex flex-col gap-2.5">
              <h3 className="comet-body-s-accented">
                Save this as <code className="font-code">{FILE}</code>
              </h3>
              <CodeHighlighter
                data={CODE}
                language={SUPPORTED_LANGUAGE.python}
                onCopy={() =>
                  trackOnboardingEvent(OpikEvent.ONBOARDING_CODE_COPIED, {
                    integration: EXAMPLE_ID,
                  })
                }
              />
            </div>
          </TimelineStep>
          <TimelineStep number={2} isLast>
            <div className="flex flex-col gap-2.5">
              <h3 className="comet-body-s-accented">Run it in your terminal</h3>
              {/* Without --no-project, uv first installs the project around it. */}
              <CodeHighlighter
                data={`uv run --no-project --with opik ${FILE}`}
                language={SUPPORTED_LANGUAGE.bash}
                onCopy={() =>
                  trackOnboardingEvent(OpikEvent.ONBOARDING_INSTALL_COPIED, {
                    integration: EXAMPLE_ID,
                  })
                }
              />
            </div>
          </TimelineStep>
        </DialogAutoScrollBody>
      </DialogContent>
    </Dialog>
  );
};

export default FirstTraceExampleDialog;

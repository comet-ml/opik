import React, { useEffect, useRef, useState } from "react";
import { AxiosError } from "axios";
import { Link } from "@tanstack/react-router";
import { ChevronDown, ChevronUp } from "lucide-react";

import CodeHighlighter from "@/shared/CodeHighlighter/CodeHighlighter";
import CopyButton from "@/shared/CopyButton/CopyButton";
import { Button } from "@/ui/button";
import { cn } from "@/lib/utils";
import { extractErrorMessage } from "@/lib/errors";
import { OpikEvent } from "@/lib/analytics/tracking";
import useLogExampleRunMutation, {
  buildExampleRunLogs,
} from "@/api/onboarding/useLogExampleRunMutation";
import { EXAMPLE_PROMPT, ExampleRun } from "@/integrations/example-runs";
import { useTrackOnboardingEvent } from "@/v2/pages-shared/onboarding/useOnboardingFlow";

type CodeExecutorProps = {
  data: string;
  copyData?: string;
  exampleRun: ExampleRun;
  workspaceName: string;
  projectName: string;
  isProjectNameLoading: boolean;
  highlightedLines?: number[];
};

const CodeExecutor: React.FC<CodeExecutorProps> = ({
  data,
  copyData,
  exampleRun,
  workspaceName,
  projectName,
  isProjectNameLoading,
  highlightedLines,
}) => {
  const [consoleIsOpened, setConsoleIsOpened] = useState(false);
  const [isReplaying, setIsReplaying] = useState(false);
  const replayTimer = useRef<ReturnType<typeof setTimeout>>(undefined);
  const trackOnboardingEvent = useTrackOnboardingEvent();
  const { mutate, variables, error, isPending, isSuccess, isError } =
    useLogExampleRunMutation({
      onFinish: (status) =>
        trackOnboardingEvent(OpikEvent.ONBOARDING_EXAMPLE_RUN, {
          integration: exampleRun.integrationId,
          status,
        }),
    });

  // A failed save ends the run at once; the answer waits for the recorded time.
  const isRunning = isPending || (isReplaying && !isError);

  useEffect(() => () => clearTimeout(replayTimer.current), []);

  const onRunCode = () => {
    setConsoleIsOpened(true);
    setIsReplaying(true);
    clearTimeout(replayTimer.current);
    replayTimer.current = setTimeout(
      () => setIsReplaying(false),
      exampleRun.durationMs,
    );
    // A retry sends the same run, so it completes a half-saved one.
    mutate(
      isError && variables
        ? variables
        : buildExampleRunLogs(exampleRun, projectName),
    );
  };

  return (
    <div
      className={cn(
        "relative overflow-hidden rounded-md border bg-primary-foreground",
        consoleIsOpened ? "border-border" : "border-transparent",
      )}
    >
      <div className="relative flex items-center justify-between border-b border-b-border py-2 pl-4 pr-2">
        <Button
          onClick={() => setConsoleIsOpened((prev) => !prev)}
          size="sm"
          className="h-7 gap-1 pl-0"
          variant="ghost"
        >
          {consoleIsOpened ? (
            <ChevronUp className="size-4" />
          ) : (
            <ChevronDown className="size-4" />
          )}
          <span>Console</span>
        </Button>
        <div className="flex items-center gap-2">
          <Button
            onClick={onRunCode}
            size="sm"
            className="h-7 gap-2 px-4"
            disabled={isRunning || isProjectNameLoading}
          >
            <span>{isRunning ? "Running..." : "Run"}</span>
          </Button>
          <CopyButton
            message="Successfully copied code"
            text={copyData || data}
            tooltipText="Copy code"
            className="h-7"
          />
        </div>
      </div>
      {consoleIsOpened && (
        <div
          role="log"
          className="comet-body-s flex min-h-32 flex-col gap-2 break-words border-b border-b-border bg-background px-4 py-3 font-code text-foreground-secondary"
        >
          <div className="text-muted-slate">
            Recorded run: this replays a real answer from the model, with its
            original timing. No code or model runs now. It adds an example trace
            to your project.
          </div>
          {isRunning && <div>Running...</div>}
          {isSuccess && !isRunning && (
            <>
              <div>Question: {EXAMPLE_PROMPT}</div>
              <div>Answer: {exampleRun.answer}</div>
              <div>
                OPIK: The example trace is in your project.{" "}
                <Link
                  to="/$workspaceName/redirect/projects"
                  params={{ workspaceName }}
                  search={{
                    name: variables.trace.project_name,
                    trace: variables.trace.id,
                  }}
                  className="text-primary underline underline-offset-2 hover:text-primary-hover"
                >
                  View it in <span>{variables.trace.project_name}</span>
                </Link>
              </div>
            </>
          )}
          {isError && !isRunning && (
            <div className="text-destructive">
              OPIK: The example trace was not saved:{" "}
              <span>{extractErrorMessage(error as AxiosError)}</span>. Click Run
              to try again.
            </div>
          )}
        </div>
      )}
      <CodeHighlighter
        data={data}
        highlightedLines={highlightedLines}
        hideCopy
      />
    </div>
  );
};

export default CodeExecutor;

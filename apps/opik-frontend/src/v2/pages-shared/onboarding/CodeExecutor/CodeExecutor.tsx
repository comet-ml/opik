import React, { useState } from "react";

import CodeMirror from "@/shared/CodeMirrorEditor/CodeMirrorEditor";
import { EditorView } from "@codemirror/view";
import { EditorState } from "@codemirror/state";
import { pythonLanguage } from "@codemirror/lang-python";
import { useCodemirrorTheme } from "@/hooks/useCodemirrorTheme";
import { useCodemirrorLineHighlight } from "@/hooks/useCodemirrorLineHighlight";
import CopyButton from "@/shared/CopyButton/CopyButton";
import { Button } from "@/ui/button";
import { ArrowRight, Loader2, Play } from "lucide-react";
import { Link } from "@tanstack/react-router";
import { DemoRun } from "@/integrations/demo-traces";
import useDemoTerminal from "./useDemoTerminal";
import DemoTerminal from "./DemoTerminal";

type CodeExecutorProps = {
  data: string;
  copyData?: string;
  demoRun: DemoRun;
  installCommand: string;
  scriptName: string;
  workspaceName: string;
  projectName: string;
  highlightedLines?: number[];
};

const CodeExecutor: React.FC<CodeExecutorProps> = ({
  data,
  copyData,
  demoRun,
  installCommand,
  scriptName,
  workspaceName,
  projectName,
  highlightedLines,
}) => {
  const theme = useCodemirrorTheme();
  const LineHighlightExtension = useCodemirrorLineHighlight({
    lines: highlightedLines,
  });
  const [isTerminalOpen, setIsTerminalOpen] = useState(false);
  const { lines, status, isTyping, run } = useDemoTerminal({
    demoRun,
    installCommand,
    scriptName,
    projectName,
  });

  const isRunning = status === "running";

  const onRun = () => {
    setIsTerminalOpen(true);
    run();
  };

  return (
    <div>
      <div className="overflow-hidden rounded-md border border-border bg-primary-foreground">
        <div className="flex items-center justify-between border-b border-border py-2 pl-4 pr-2">
          <span className="comet-body-s font-code text-muted-slate">
            {scriptName}
          </span>
          <div className="flex items-center gap-2">
            <Button
              onClick={onRun}
              size="sm"
              className="h-7 gap-1.5 px-3"
              disabled={isRunning}
            >
              {isRunning ? (
                <Loader2 className="size-3.5 animate-spin" />
              ) : (
                <Play className="size-3.5" />
              )}
              <span>{isRunning ? "Running" : "Run"}</span>
            </Button>
            <CopyButton
              message="Successfully copied code"
              text={copyData || data}
              tooltipText="Copy code"
              className="h-7"
            />
          </div>
        </div>
        <CodeMirror
          theme={theme}
          value={data}
          extensions={[
            pythonLanguage,
            EditorView.lineWrapping,
            EditorState.readOnly.of(true),
            EditorView.editable.of(false),
            LineHighlightExtension,
          ]}
        />
      </div>
      {isTerminalOpen && (
        <DemoTerminal
          lines={lines}
          status={status}
          isTyping={isTyping}
          workspaceName={workspaceName}
          projectName={projectName}
          onClose={() => setIsTerminalOpen(false)}
        />
      )}
      {isTerminalOpen && status === "done" && (
        <div className="mt-3 flex justify-end">
          <Button size="sm" asChild>
            <Link
              to="/$workspaceName/redirect/projects"
              params={{ workspaceName }}
              search={{ name: projectName }}
            >
              <span>View your trace</span>
              <ArrowRight className="ml-1.5 size-3.5" />
            </Link>
          </Button>
        </div>
      )}
    </div>
  );
};

export default CodeExecutor;

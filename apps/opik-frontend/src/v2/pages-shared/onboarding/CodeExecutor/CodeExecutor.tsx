import React, { useState } from "react";

import CodeMirror from "@/shared/CodeMirrorEditor/CodeMirrorEditor";
import { EditorView } from "@codemirror/view";
import { EditorState } from "@codemirror/state";
import { pythonLanguage } from "@codemirror/lang-python";
import { useCodemirrorTheme } from "@/hooks/useCodemirrorTheme";
import { useCodemirrorLineHighlight } from "@/hooks/useCodemirrorLineHighlight";
import CopyButton from "@/shared/CopyButton/CopyButton";
import { Button } from "@/ui/button";
import { ChevronDown, ChevronUp } from "lucide-react";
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
  const [consoleIsOpened, setConsoleIsOpened] = useState(false);
  const { lines, status, isTyping, run } = useDemoTerminal({
    demoRun,
    installCommand,
    scriptName,
    projectName,
  });

  const isRunning = status === "running";

  const onRunCode = () => {
    setConsoleIsOpened(true);
    run();
  };

  return (
    <div
      className={`relative overflow-hidden rounded-md border bg-primary-foreground ${
        consoleIsOpened ? "border-border" : "border-transparent"
      }`}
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
            disabled={isRunning}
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
        <DemoTerminal
          lines={lines}
          status={status}
          isTyping={isTyping}
          workspaceName={workspaceName}
          projectName={projectName}
        />
      )}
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
  );
};

export default CodeExecutor;

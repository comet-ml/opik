import React, { useEffect, useRef } from "react";
import { Link } from "@tanstack/react-router";
import { TerminalLine, TerminalStatus } from "./useDemoTerminal";

const DEMO_DIRECTORY = "opik-demo";

type DemoTerminalProps = {
  lines: TerminalLine[];
  status: TerminalStatus;
  isTyping: boolean;
  workspaceName: string;
  projectName: string;
};

const Prompt: React.FC<{ failed?: boolean }> = ({ failed }) => (
  <span className="font-bold">
    <span className={failed ? "text-destructive" : "text-success"}>➜</span>
    <span className="text-[var(--codemirror-syntax-blue)]">{`  ${DEMO_DIRECTORY} `}</span>
  </span>
);

const Cursor = () => (
  <span className="inline-block h-[1.15em] w-[0.6em] translate-y-[0.2em] animate-caret-blink bg-foreground-secondary" />
);

const getProjectUrl = (workspaceName: string, projectName: string) => {
  const basePath = (import.meta.env.VITE_BASE_URL || "/").replace(/\/$/, "");
  return `${window.location.origin}${basePath}/${workspaceName}/redirect/projects?name=${encodeURIComponent(projectName)}`;
};

const DemoTerminal: React.FC<DemoTerminalProps> = ({
  lines,
  status,
  isTyping,
  workspaceName,
  projectName,
}) => {
  const bodyRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (bodyRef.current) {
      bodyRef.current.scrollTop = bodyRef.current.scrollHeight;
    }
  }, [lines]);

  const renderLine = (line: TerminalLine, index: number) => {
    const isLast = index === lines.length - 1;

    switch (line.kind) {
      case "command":
        return (
          <div key={index} className="text-foreground">
            <Prompt />
            <span>{line.text}</span>
            {isTyping && isLast && <Cursor />}
          </div>
        );
      case "opik-link":
        return (
          <div key={index} className="text-muted-slate">
            <span>{`OPIK: Started logging traces to the "${projectName}" project at `}</span>
            <Link
              to="/$workspaceName/redirect/projects"
              params={{ workspaceName }}
              search={{ name: projectName }}
              className="text-primary underline underline-offset-2 hover:text-primary-hover"
            >
              {getProjectUrl(workspaceName, projectName)}
            </Link>
            <span>.</span>
          </div>
        );
      case "result":
        return (
          <div key={index} className="text-foreground">
            {line.text}
          </div>
        );
      case "error":
        return (
          <div key={index} className="text-destructive">
            {line.text}
          </div>
        );
      default:
        return (
          <div key={index} className="text-muted-slate">
            {line.text}
          </div>
        );
    }
  };

  return (
    <div
      ref={bodyRef}
      translate="no"
      className="h-[240px] w-full overflow-y-auto whitespace-pre-wrap break-words border-b border-border bg-background px-4 py-3 font-code text-[13px] leading-[1.6]"
    >
      {lines.map(renderLine)}
      {status === "running" && !isTyping && <Cursor />}
      {status !== "running" && (
        <div>
          <Prompt failed={status === "failed"} />
          <Cursor />
        </div>
      )}
    </div>
  );
};

export default DemoTerminal;

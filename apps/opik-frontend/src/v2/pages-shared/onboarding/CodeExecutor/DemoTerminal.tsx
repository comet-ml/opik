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
  onClose: () => void;
};

const Prompt: React.FC<{ failed?: boolean }> = ({ failed }) => (
  <span className="font-bold">
    <span
      className={
        failed ? "text-[var(--terminal-red)]" : "text-[var(--terminal-green)]"
      }
    >
      ➜
    </span>
    <span className="text-[var(--terminal-cyan)]">{`  ${DEMO_DIRECTORY} `}</span>
  </span>
);

const Cursor = () => (
  <span className="inline-block h-[1.15em] w-[0.6em] translate-y-[0.2em] animate-caret-blink bg-[var(--terminal-foreground)]" />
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
  onClose,
}) => {
  const windowRef = useRef<HTMLDivElement>(null);
  const bodyRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    windowRef.current?.scrollIntoView({ behavior: "smooth", block: "nearest" });
  }, []);

  useEffect(() => {
    if (bodyRef.current) {
      bodyRef.current.scrollTop = bodyRef.current.scrollHeight;
    }
  }, [lines]);

  const isRunning = status === "running";
  const isFinished = status === "done" || status === "failed";

  const renderLine = (line: TerminalLine, index: number) => {
    const isLast = index === lines.length - 1;

    switch (line.kind) {
      case "command":
        return (
          <div key={index}>
            <Prompt />
            <span>{line.text}</span>
            {isTyping && isLast && <Cursor />}
          </div>
        );
      case "opik-link":
        return (
          <div key={index} className="text-[var(--terminal-muted)]">
            <span>{`OPIK: Started logging traces to the "${projectName}" project at `}</span>
            <Link
              to="/$workspaceName/redirect/projects"
              params={{ workspaceName }}
              search={{ name: projectName }}
              className="text-[var(--terminal-blue)] underline underline-offset-2 hover:text-[var(--terminal-foreground)]"
            >
              {getProjectUrl(workspaceName, projectName)}
            </Link>
            <span>.</span>
          </div>
        );
      case "result":
        return (
          <div key={index} className="text-[var(--terminal-foreground)]">
            {line.text}
          </div>
        );
      case "error":
        return (
          <div key={index} className="text-[var(--terminal-red)]">
            {line.text}
          </div>
        );
      default:
        return (
          <div key={index} className="text-[var(--terminal-muted)]">
            {line.text}
          </div>
        );
    }
  };

  return (
    <div
      ref={windowRef}
      translate="no"
      className="mt-3 overflow-hidden rounded-lg border border-[var(--terminal-border)] bg-[var(--terminal-background)] shadow-lg"
    >
      <div className="relative flex h-8 items-center border-b border-[var(--terminal-border)] bg-[var(--terminal-titlebar)] px-3">
        <div className="group flex items-center gap-2">
          <button
            type="button"
            aria-label="Close terminal"
            onClick={onClose}
            disabled={isRunning}
            className="flex size-3 items-center justify-center rounded-full bg-[var(--terminal-dot-red)] text-[9px] font-bold leading-none text-black/60 disabled:cursor-default"
          >
            <span className="opacity-0 group-hover:opacity-100">×</span>
          </button>
          <span className="size-3 rounded-full bg-[var(--terminal-dot-yellow)]" />
          <span className="size-3 rounded-full bg-[var(--terminal-dot-green)]" />
        </div>
        <div className="pointer-events-none absolute inset-x-0 text-center font-code text-xs text-[var(--terminal-muted)]">
          {`${DEMO_DIRECTORY}: zsh`}
        </div>
      </div>
      <div
        ref={bodyRef}
        className="h-[260px] overflow-y-auto whitespace-pre-wrap break-words px-4 py-3 font-code text-[13px] leading-[1.6] text-[var(--terminal-foreground)]"
      >
        {lines.map(renderLine)}
        {isRunning && !isTyping && <Cursor />}
        {isFinished && (
          <div>
            <Prompt failed={status === "failed"} />
            <Cursor />
          </div>
        )}
      </div>
    </div>
  );
};

export default DemoTerminal;

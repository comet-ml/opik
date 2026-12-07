import { useState } from "react";
import { logDemoRun } from "@/api/onboarding/logDemoRun";
import { DEMO_PROMPT, DemoRun } from "@/integrations/demo-traces";

export type TerminalLine = {
  kind: "command" | "output" | "result" | "error" | "opik-link";
  text: string;
};

export type TerminalStatus = "idle" | "running" | "done" | "failed";

type UseDemoTerminalArgs = {
  demoRun: DemoRun;
  installCommand: string;
  scriptName: string;
  projectName: string;
};

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

const getInstalledPackages = (installCommand: string) =>
  installCommand
    .split(" ")
    .slice(2)
    .filter((token) => token && !token.startsWith("-"))
    .sort();

const useDemoTerminal = ({
  demoRun,
  installCommand,
  scriptName,
  projectName,
}: UseDemoTerminalArgs) => {
  const [lines, setLines] = useState<TerminalLine[]>([]);
  const [status, setStatus] = useState<TerminalStatus>("idle");
  const [isTyping, setIsTyping] = useState(false);

  const append = (kind: TerminalLine["kind"], text = "") =>
    setLines((prev) => [...prev, { kind, text }]);

  const typeCommand = async (command: string) => {
    setIsTyping(true);
    append("command");
    await sleep(450);
    for (let length = 1; length <= command.length; length++) {
      const text = command.slice(0, length);
      setLines((prev) => [...prev.slice(0, -1), { kind: "command", text }]);
      await sleep(20 + Math.random() * 45);
    }
    await sleep(300);
    setIsTyping(false);
  };

  const run = async () => {
    setLines([]);
    setStatus("running");

    await typeCommand(installCommand);
    const packages = getInstalledPackages(installCommand);
    for (const name of packages) {
      await sleep(150 + Math.random() * 350);
      append("output", `Collecting ${name}`);
    }
    await sleep(500);
    append("output", `Installing collected packages: ${packages.join(", ")}`);
    await sleep(900);
    append("output", `Successfully installed ${packages.join(" ")}`);

    await typeCommand(`python ${scriptName}`);
    try {
      await logDemoRun(demoRun, projectName);
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      append("error", `OPIK: Failed to log the trace: ${message}`);
      setStatus("failed");
      return;
    }
    append("opik-link");
    await sleep(demoRun.durationMs);
    append("result", `Question: ${DEMO_PROMPT}`);
    append("result", `Answer: ${demoRun.answer}`);
    setStatus("done");
  };

  return { lines, status, isTyping, run };
};

export default useDemoTerminal;

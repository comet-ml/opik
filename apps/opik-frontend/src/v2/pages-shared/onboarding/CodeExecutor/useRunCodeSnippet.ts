import { useState } from "react";
import { logDemoRun } from "@/api/onboarding/logDemoRun";
import { DemoRun } from "@/integrations/demo-traces";
import { REAL_LOGS_PLACEHOLDER } from "@/integrations/integration-logs";

type UseRunCodeSnippetArgs = {
  demoRun: DemoRun;
  executionLogs: string[];
  projectName: string;
};

const useRunCodeSnippet = ({
  demoRun,
  executionLogs,
  projectName,
}: UseRunCodeSnippetArgs) => {
  const [consoleOutput, setConsoleOutput] = useState<string[]>([]);
  const [isRunning, setIsRunning] = useState(false);

  const executeCode = async () => {
    setIsRunning(true);
    setConsoleOutput([]);

    for (const log of executionLogs) {
      if (log === REAL_LOGS_PLACEHOLDER) {
        try {
          await logDemoRun(demoRun, projectName);
          continue;
        } catch (error) {
          const errorText =
            error instanceof Error ? error.message : String(error);

          setConsoleOutput((prev) => [...prev, errorText]);
          break;
        }
      }
      await new Promise((resolve) => setTimeout(resolve, Math.random() * 1000));
      setConsoleOutput((prev) => [...prev, log]);
    }

    setIsRunning(false);
  };

  return {
    executeCode,
    consoleOutput,
    isRunning,
  };
};

export default useRunCodeSnippet;

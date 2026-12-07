import { useState } from "react";
import { logDemoTrace } from "@/api/onboarding/logDemoTrace";
import { DemoTrace } from "@/integrations/demo-traces";
import { REAL_LOGS_PLACEHOLDER } from "@/integrations/integration-logs";

type UseRunCodeSnippetArgs = {
  demoTrace: DemoTrace;
  executionLogs: string[];
  projectName: string;
};

const useRunCodeSnippet = ({
  demoTrace,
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
          await logDemoTrace(demoTrace, projectName);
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

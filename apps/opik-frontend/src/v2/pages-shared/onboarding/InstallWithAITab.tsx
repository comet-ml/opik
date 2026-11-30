import React from "react";
import { useUserApiKey, useActiveWorkspaceName } from "@/store/AppStore";
import { buildDocsUrl } from "@/v2/lib/utils";
import TimelineStep from "@/shared/TimelineStep/TimelineStep";
import CodeSnippet from "@/shared/CodeSnippet/CodeSnippet";
import { BASE_API_URL } from "@/api/api";
import { INSTALL_OPIK_SKILLS_COMMAND } from "@/constants/shared";
import { maskAPIKey } from "@/lib/utils";
import OpenPromptButton from "@/v2/pages-shared/onboarding/OpenPromptButton";

const OPIK_CLOUD_API_URL = "https://www.comet.com/opik/api";
const OPIK_INSTRUMENT_SKILL_URL =
  "https://raw.githubusercontent.com/comet-ml/opik-skills/main/skills/opik-instrument/SKILL.md";

type InstrumentPromptSettings = {
  workspaceName: string;
  projectName: string;
  apiKey?: string;
};

const buildInstrumentPrompt = ({
  workspaceName,
  projectName,
  apiKey,
}: InstrumentPromptSettings) => {
  const apiUrl = new URL(BASE_API_URL, window.location.origin).toString();

  return [
    "Add Opik tracing to my agent and confirm that a trace reaches Opik.",
    "",
    "1. If this folder is not my agent's project, ask me for the project folder before you change anything.",
    `2. Use your opik-instrument skill if you have it. If not, read it at ${OPIK_INSTRUMENT_SKILL_URL}. Follow it with these Opik settings:`,
    ...(apiKey ? [`OPIK_API_KEY=${apiKey}`] : []),
    `OPIK_WORKSPACE=${workspaceName}`,
    ...(projectName ? [`OPIK_PROJECT_NAME=${projectName}`] : []),
    ...(apiUrl !== OPIK_CLOUD_API_URL ? [`OPIK_URL_OVERRIDE=${apiUrl}`] : []),
    `3. If you did not have the skill, install the Opik skills for my next sessions with \`${INSTALL_OPIK_SKILLS_COMMAND}\` when the trace is confirmed. Skip this step if npx is not available.`,
  ].join("\n");
};

interface InstallWithAITabProps {
  traceReceived: boolean;
  agentName?: string;
  showTraceStep?: boolean;
}

const InstallWithAITab: React.FC<InstallWithAITabProps> = ({
  traceReceived,
  agentName = "",
  showTraceStep = true,
}) => {
  const apiKey = useUserApiKey();
  const workspaceName = useActiveWorkspaceName();

  const prompt = buildInstrumentPrompt({
    workspaceName,
    projectName: agentName,
    apiKey,
  });
  const displayedPrompt = buildInstrumentPrompt({
    workspaceName,
    projectName: agentName,
    apiKey: apiKey && maskAPIKey(apiKey),
  });

  return (
    <div className="flex flex-col gap-4 px-1">
      <div className="flex flex-col">
        <TimelineStep number={1} isLast={!showTraceStep}>
          <div className="flex flex-col gap-2.5">
            <div className="flex items-center justify-between gap-2">
              <h4 className="comet-body-s-accented">
                Give this prompt to your coding agent
              </h4>
              <OpenPromptButton prompt={prompt} />
            </div>
            <CodeSnippet
              title="Prompt"
              code={displayedPrompt}
              copyText={prompt}
            />
          </div>
        </TimelineStep>

        {showTraceStep && (
          <TimelineStep isLast completed={traceReceived}>
            <div className="flex flex-col gap-1">
              <h4 className="comet-body-s-accented text-primary">
                {traceReceived
                  ? "First trace received! You're all set."
                  : "Waiting for first trace…"}
              </h4>
              <p className="comet-body-xs text-muted-slate">
                {traceReceived ? (
                  "Traces are flowing. You can now debug, evaluate, and optimize."
                ) : (
                  <>
                    Connect your agent to Opik for observability, evaluation and
                    optimization.{" "}
                    <a
                      href={buildDocsUrl("/faq", "#troubleshooting")}
                      target="_blank"
                      rel="noopener noreferrer"
                      className="underline hover:text-foreground"
                    >
                      Why isn&apos;t my trace showing?
                    </a>
                  </>
                )}
              </p>
            </div>
          </TimelineStep>
        )}
      </div>
    </div>
  );
};

export default InstallWithAITab;

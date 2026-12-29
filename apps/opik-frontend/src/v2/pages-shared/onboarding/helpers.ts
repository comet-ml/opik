import { BASE_API_URL } from "@/api/api";

const OPIK_CLOUD_API_URL = "https://www.comet.com/opik/api";
const OPIK_INSTRUMENT_SKILL_URL =
  "https://raw.githubusercontent.com/comet-ml/opik-skills/main/skills/opik-instrument/SKILL.md";

type InstrumentPromptSettings = {
  workspaceName: string;
  projectName: string;
  apiKey?: string;
};

export const buildInstrumentPrompt = ({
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
  ].join("\n");
};

import typescriptLogoUrl from "@/icons/ts-logo.svg";
import vercelAILogoUrl from "/images/integrations/vercel-ai.png";
import typescriptCode from "@/integrations/integration-scripts/TypeScript.ts.txt?raw";
import vercelAITypeScriptCode from "@/integrations/integration-scripts/VercelAI.ts.txt?raw";
import pythonLogoUrl from "/images/integrations/python.png";
import openAILogoUrl from "/images/integrations/openai.png";
import openAIWhiteLogoUrl from "/images/integrations/openai-white.png";
import anthropicLogoUrl from "/images/integrations/anthropic.png";
import bedrockLogoUrl from "/images/integrations/bedrock.png";
import bedrockWhiteLogoUrl from "/images/integrations/bedrock-white.png";
import geminiLogoUrl from "/images/integrations/gemini.png";
import groqLogoUrl from "/images/integrations/groq.png";
import langChainLogoUrl from "/images/integrations/langchain.png";
import langGraphLogoUrl from "/images/integrations/langgraph.png";
import llamaIndexLogoUrl from "/images/integrations/llamaindex.png";
import haystackLogoUrl from "/images/integrations/haystack.png";
import liteLLMLogoUrl from "/images/integrations/litellm.png";
import ragasLogoUrl from "/images/integrations/ragas.png";
import dspyLogoUrl from "/images/integrations/dspy.png";

import agnoLogoUrl from "/images/integrations/agno.png";
import agentspecLogoUrl from "/images/integrations/agentspec.png";
import autogenLogoUrl from "/images/integrations/autogen.png";
import crewaiLogoUrl from "/images/integrations/crewai.png";
import deepseekLogoUrl from "/images/integrations/deepseek.png";
// import difyLogoUrl from "/images/integrations/dify.png";
import googleAdkLogoUrl from "/images/integrations/google-adk.png";
import guardrailsaiLogoUrl from "/images/integrations/guardrailsai.png";
import ollamaLogoUrl from "/images/integrations/ollama.png";
import ollamaWhiteLogoUrl from "/images/integrations/ollama-white.png";
import openclawLogoUrl from "/images/integrations/openclaw.svg";
import openrouterLogoUrl from "/images/integrations/openrouter.png";
import openrouterWhiteLogoUrl from "/images/integrations/openrouter-white.png";
import predibaseLogoUrl from "/images/integrations/predibase.png";
// import pydanticaiLogoUrl from "/images/integrations/pydanticai.png";
// import smolagentsLogoUrl from "/images/integrations/smolagents.png";
// import strandsAgentsLogoUrl from "/images/integrations/strands-agents.png";
// import vercelAiLogoUrl from "/images/integrations/vercel-ai.png";
// import watsonxLogoUrl from "/images/integrations/watsonx.png";

import functionDecoratorsCode from "@/integrations/integration-scripts/FunctionDecorators.py?raw";
import openAiCode from "@/integrations/integration-scripts/OpenAI.py?raw";
import anthropicCode from "@/integrations/integration-scripts/Anthropic.py?raw";
import bedrockCode from "@/integrations/integration-scripts/Bedrock.py?raw";
import geminiCode from "@/integrations/integration-scripts/Gemini.py?raw";
import groqCode from "@/integrations/integration-scripts/Groq.py?raw";
import langChainCode from "@/integrations/integration-scripts/LangChain.py?raw";
import langGraphCode from "@/integrations/integration-scripts/LangGraph.py?raw";
import llamaIndexCode from "@/integrations/integration-scripts/LlamaIndex.py?raw";
import haystackCode from "@/integrations/integration-scripts/Haystack.py?raw";
import liteLLMCode from "@/integrations/integration-scripts/LiteLLM.py?raw";
import ragasCode from "@/integrations/integration-scripts/Ragas.py?raw";
import dspyCode from "@/integrations/integration-scripts/DSPy.py?raw";

import { EXAMPLE_RUNS, ExampleRun } from "@/integrations/example-runs";

import ollamaCode from "@/integrations/integration-scripts/Ollama.py?raw";
import crewaiCode from "@/integrations/integration-scripts/CrewAI.py?raw";
import adkCode from "@/integrations/integration-scripts/ADK.py?raw";
import openrouterCode from "@/integrations/integration-scripts/OpenRouter.py?raw";
import agentspecCode from "@/integrations/integration-scripts/AgentSpec.py?raw";
import autogenCode from "@/integrations/integration-scripts/AutoGen.py?raw";
import agnoCode from "@/integrations/integration-scripts/Agno.py?raw";
import deepseekCode from "@/integrations/integration-scripts/DeepSeek.py?raw";
// import difyCode from "@/integration-scripts/Dify.py?raw";
import guardrailsaiCode from "@/integrations/integration-scripts/GuardrailsAI.py?raw";
import predibaseCode from "@/integrations/integration-scripts/Predibase.py?raw";
// import pydanticaiCode from "@/integration-scripts/PydanticAI.py?raw";
// import smolagentsCode from "@/integration-scripts/Smolagents.py?raw";
import { buildDocsUrl } from "@/lib/utils";
import { SUPPORTED_LANGUAGE } from "@/constants/codeLanguage";
// import strandsAgentsCode from "@/integration-scripts/StrandsAgents.py?raw";
// import vercelAiCode from "@/integration-scripts/VercelAI.py?raw";
// import watsonxCode from "@/integration-scripts/WatsonX.py?raw";
// import openAIAgentsCode from "@/integration-scripts/OpenAIAgents.py?raw";

export type IntegrationStepConfig = {
  title: string;
  description?: string;
  code: string;
  language?: SUPPORTED_LANGUAGE;
};

export type Integration = {
  id: string;
  title: string;
  description?: string;
  category: string;
  icon: string;
  whiteIcon?: string;
  code: string;
  tag?: string;
  installCommand: string;
  // For open-source Opik, when the command asks for an API key by default.
  localInstallCommand?: string;
  installTitle?: string;
  installDescription?: string;
  codeLanguage?: SUPPORTED_LANGUAGE;
  // When set, the dialog renders these instead of the single
  // "Run the following code" block. Each entry becomes its own
  // IntegrationStep row. Useful for integrations with a multi-step
  // CLI/config flow (e.g. OpenClaw) where one big code block doesn't
  // map cleanly to the underlying README structure.
  additionalSteps?: IntegrationStepConfig[];
  docsLink: string;
  exampleRun?: ExampleRun;
};

export const INTEGRATION_CATEGORIES = {
  ALL: "All integrations",
  LLM_PROVIDERS: "LLM providers",
  FRAMEWORKS_TOOLS: "Frameworks & tools",
  AGENTS_OPTIMIZATION: "Agents optimization",
} as const;

export const INTEGRATIONS: Integration[] = [
  {
    id: "function-decorators",
    title: "Function decorators",
    category: INTEGRATION_CATEGORIES.ALL,
    icon: pythonLogoUrl,
    code: functionDecoratorsCode,
    installCommand: "pip install -U opik",
    docsLink: buildDocsUrl("/tracing/advanced/log_traces"),
  },
  {
    id: "openai",
    title: "OpenAI",
    description: "LLM provider",
    category: INTEGRATION_CATEGORIES.LLM_PROVIDERS,
    icon: openAILogoUrl,
    whiteIcon: openAIWhiteLogoUrl,
    code: openAiCode,
    installCommand: "pip install -U opik openai",
    docsLink: buildDocsUrl("/integrations/openai"),
    exampleRun: EXAMPLE_RUNS.openai,
  },
  // TODO: Code snippet required
  // {
  //   id: "optimize-openai",
  //   title: "Optimize OpenAI",
  //   description: "Agent optimization",
  //   category: INTEGRATION_CATEGORIES.AGENTS_OPTIMIZATION,
  //   icon: openAILogoUrl,
  //   code: openAIAgentsCode,
  //   installCommand: "pip install opik openai-agents",
  //   isHidden: true,
  // },
  {
    id: "anthropic",
    title: "Anthropic",
    description: "LLM provider",
    category: INTEGRATION_CATEGORIES.LLM_PROVIDERS,
    icon: anthropicLogoUrl,
    code: anthropicCode,
    installCommand: "pip install -U opik anthropic",
    docsLink: buildDocsUrl("/integrations/anthropic"),
    exampleRun: EXAMPLE_RUNS.anthropic,
  },

  {
    id: "openclaw",
    title: "OpenClaw",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: openclawLogoUrl,
    code: "",
    installCommand: "openclaw plugins install clawhub:@opik/opik-openclaw",
    installTitle: "1. Install the OpenClaw plugin",
    installDescription:
      "Run this in your OpenClaw Gateway environment to install the Opik plugin.",
    additionalSteps: [
      {
        title: "2. Configure the plugin",
        description:
          "The setup wizard validates your endpoint and credentials, then writes config under plugins.entries.opik-openclaw.",
        code: "openclaw opik configure",
        language: SUPPORTED_LANGUAGE.bash,
      },
      {
        title: "3. Check effective settings",
        description: "Print the active Opik configuration to verify the setup.",
        code: "openclaw opik status",
        language: SUPPORTED_LANGUAGE.bash,
      },
      {
        title: "4. Start the gateway and send a test message",
        description:
          'Traces will stream into your "PROJECT_NAME_PLACEHOLDER" Opik project.',
        code: 'openclaw gateway run\nopenclaw message send "hello from openclaw"',
        language: SUPPORTED_LANGUAGE.bash,
      },
    ],
    docsLink: buildDocsUrl("/integrations/openclaw"),
  },
  {
    id: "bedrock",
    title: "Bedrock",
    description: "LLM provider",
    category: INTEGRATION_CATEGORIES.LLM_PROVIDERS,
    icon: bedrockLogoUrl,
    whiteIcon: bedrockWhiteLogoUrl,
    code: bedrockCode,
    installCommand: "pip install -U opik boto3",
    docsLink: buildDocsUrl("/integrations/bedrock"),
  },
  {
    id: "gemini",
    title: "Gemini",
    description: "LLM provider",
    category: INTEGRATION_CATEGORIES.LLM_PROVIDERS,
    icon: geminiLogoUrl,
    code: geminiCode,
    installCommand: "pip install -U opik google-genai",
    docsLink: buildDocsUrl("/integrations/gemini"),
  },
  {
    id: "ollama",
    title: "Ollama",
    description: "LLM provider",
    category: INTEGRATION_CATEGORIES.LLM_PROVIDERS,
    icon: ollamaLogoUrl,
    whiteIcon: ollamaWhiteLogoUrl,
    code: ollamaCode,
    installCommand: "pip install -U opik ollama",
    docsLink: buildDocsUrl("/integrations/ollama"),
  },
  {
    id: "langchain",
    title: "LangChain",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: langChainLogoUrl,
    code: langChainCode,
    installCommand: "pip install -U opik langchain langchain_openai",
    docsLink: buildDocsUrl("/integrations/langchain"),
  },

  {
    id: "langgraph",
    title: "LangGraph",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: langGraphLogoUrl,
    code: langGraphCode,
    installCommand: "pip install -U opik langgraph langchain",
    docsLink: buildDocsUrl("/integrations/langgraph"),
  },
  {
    id: "llamaindex",
    title: "LlamaIndex",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: llamaIndexLogoUrl,
    code: llamaIndexCode,
    installCommand:
      "pip install -U opik llama-index llama-index-agent-openai llama-index-llms-openai llama-index-callbacks-opik",

    docsLink: buildDocsUrl("/integrations/llama_index"),
  },
  {
    id: "haystack",
    title: "Haystack",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: haystackLogoUrl,
    code: haystackCode,
    installCommand: "pip install -U opik haystack-ai",
    docsLink: buildDocsUrl("/integrations/haystack"),
  },
  {
    id: "litellm",
    title: "LiteLLM",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: liteLLMLogoUrl,
    code: liteLLMCode,
    installCommand: 'pip install -U "opik[evaluation]"',
    docsLink: buildDocsUrl("/integrations/litellm"),
  },

  {
    id: "crewai",
    title: "CrewAI",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: crewaiLogoUrl,
    code: crewaiCode,
    installCommand: "pip install -U opik crewai crewai-tools",
    docsLink: buildDocsUrl("/integrations/crewai"),
  },
  {
    id: "dspy",
    title: "DSPy",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: dspyLogoUrl,
    code: dspyCode,
    installCommand: "pip install -U opik dspy",
    docsLink: buildDocsUrl("/integrations/dspy"),
  },
  {
    id: "ragas",
    title: "Ragas",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: ragasLogoUrl,
    code: ragasCode,
    installCommand: "pip install -U opik ragas",
    docsLink: buildDocsUrl("/integrations/ragas"),
  },
  {
    id: "groq",
    title: "Groq",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: groqLogoUrl,
    code: groqCode,
    installCommand: 'pip install -U "opik[evaluation]"',
    docsLink: buildDocsUrl("/integrations/groq"),
  },

  {
    id: "google-adk",
    title: "Google ADK",
    description: "LLM provider",
    category: INTEGRATION_CATEGORIES.LLM_PROVIDERS,
    icon: googleAdkLogoUrl,
    code: adkCode,
    installCommand: 'pip install -U "opik[evaluation]" google-adk',
    docsLink: buildDocsUrl("/integrations/adk"),
  },
  // TODO: Code snippet required
  // {
  //   id: "optimize-google-adk",
  //   title: "Optimize Google ADK",
  //   description: "Agent optimization",
  //   category: INTEGRATION_CATEGORIES.AGENTS_OPTIMIZATION,
  //   icon: googleAdkLogoUrl,
  //   code: "# Google ADK optimization code coming soon",
  //   installCommand: "pip install opik google-adk",
  //   isHidden: true,
  // },
  {
    id: "openrouter",
    title: "OpenRouter",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: openrouterLogoUrl,
    whiteIcon: openrouterWhiteLogoUrl,
    code: openrouterCode,
    installCommand: "pip install -U opik openai",
    docsLink: buildDocsUrl("/integrations/openrouter"),
  },
  {
    id: "autogen",
    title: "AutoGen",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: autogenLogoUrl,
    code: autogenCode,
    installCommand:
      'pip install -U "autogen-agentchat" "autogen-ext[openai]" opik opentelemetry-sdk opentelemetry-instrumentation-openai opentelemetry-exporter-otlp',
    docsLink: buildDocsUrl("/integrations/autogen"),
  },
  {
    id: "agentspec",
    title: "Agent Spec",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: agentspecLogoUrl,
    code: agentspecCode,
    installCommand:
      'pip install -U opik "pyagentspec[langgraph]" opentelemetry-sdk opentelemetry-instrumentation',
    docsLink: buildDocsUrl("/integrations/agentspec"),
  },
  {
    id: "agno",
    title: "Agno",
    description: "LLM provider",
    category: INTEGRATION_CATEGORIES.LLM_PROVIDERS,
    icon: agnoLogoUrl,
    code: agnoCode,
    installCommand:
      "pip install -U opik agno openai opentelemetry-sdk opentelemetry-exporter-otlp openinference-instrumentation-agno yfinance",
    docsLink: buildDocsUrl("/integrations/agno"),
  },
  {
    id: "deepseek",
    title: "DeepSeek",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: deepseekLogoUrl,
    code: deepseekCode,
    installCommand: "pip install -U opik openai",
    docsLink: buildDocsUrl("/integrations/deepseek"),
  },
  // TODO: custom UI required
  // {
  //   id: "dify",
  //   title: "Dify",
  //   description: "LLM provider",
  //   category: INTEGRATION_CATEGORIES.LLM_PROVIDERS,
  //   icon: difyLogoUrl,
  //   code: difyCode,
  //   installCommand: "pip install opik requests",
  //   isHidden: true,
  // },
  {
    id: "guardrailsai",
    title: "GuardrailsAI",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: guardrailsaiLogoUrl,
    code: guardrailsaiCode,
    installCommand:
      "pip install -U opik guardrails-ai \nguardrails configure \nguardrails hub install hub://guardrails/politeness_check",

    docsLink: buildDocsUrl("/integrations/guardrails-ai"),
  },

  {
    id: "predibase",
    title: "Predibase",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: predibaseLogoUrl,
    code: predibaseCode,
    installCommand: "pip install -U opik predibase langchain",
    docsLink: buildDocsUrl("/integrations/predibase"),
  },
  // TODO: Not working, error
  // {
  //   id: "pydanticai",
  //   title: "PydanticAI",
  //   description: "Frameworks & tools",
  //   category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
  //   icon: pydanticaiLogoUrl,
  //   code: pydanticaiCode,
  //   installCommand:
  //     "pip install --upgrade --quiet opik pydantic-ai logfire 'logfire[httpx]'",
  //   isHidden: true,
  // },
  // Replaced with "View all integrations" card in the grid
  // {
  //   id: "smolagents",
  //   title: "Smolagents",
  //   description: "Frameworks & tools",
  //   category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
  //   icon: smolagentsLogoUrl,
  //   code: smolagentsCode,
  //   installCommand: "pip install -U opik 'smolagents[telemetry,toolkit]'",
  //   docsLink: buildDocsUrl("/integrations/smolagents"),
  // },
  // TODO: Outdated code
  // {
  //   id: "strands-agents",
  //   title: "Strands Agents",
  //   description: "Frameworks & tools",
  //   category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
  //   icon: strandsAgentsLogoUrl,
  //   code: strandsAgentsCode,
  //   installCommand: "pip install -U 'strands-agents' 'strands-agents-tools' opentelemetry-exporter-otlp opik",
  //   isHidden: true,
  // },
  // TODO: custom UI required
  // {
  //   id: "vercel-ai",
  //   title: "Vercel AI",
  //   description: "Frameworks & tools",
  //   category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
  //   icon: vercelAiLogoUrl,
  //   code: vercelAiCode,
  //   installCommand: "npm install @opik/ai ai",
  //   isHidden: true,
  // },
  // TODO: Broken code
  // {
  //   id: "watsonx",
  //   title: "WatsonX",
  //   description: "LLM provider",
  //   category: INTEGRATION_CATEGORIES.LLM_PROVIDERS,
  //   icon: watsonxLogoUrl,
  //   code: watsonxCode,
  //   installCommand: "pip install -U opik litellm",
  //   isHidden: true,
  // },
];

const VERCEL_AI_INSTALL =
  "npm install opik-vercel ai @ai-sdk/openai @ai-sdk/otel @opentelemetry/sdk-node";

// Shown only in the test variant of Get started, until the test ends.
export const TYPESCRIPT_INTEGRATIONS: Integration[] = [
  {
    id: "typescript-sdk",
    title: "TypeScript SDK",
    category: INTEGRATION_CATEGORIES.ALL,
    icon: typescriptLogoUrl,
    code: typescriptCode,
    codeLanguage: SUPPORTED_LANGUAGE.typescript,
    installCommand: "npx opik-ts configure",
    localInstallCommand: "npx opik-ts configure --use-local",
    installTitle: "1. Install and configure Opik",
    installDescription: "Run this in the folder of your app.",
    docsLink: buildDocsUrl("/reference/typescript-sdk/overview"),
  },
  {
    id: "vercel-ai-sdk",
    title: "Vercel AI SDK",
    description: "Frameworks & tools",
    category: INTEGRATION_CATEGORIES.FRAMEWORKS_TOOLS,
    icon: vercelAILogoUrl,
    code: vercelAITypeScriptCode,
    codeLanguage: SUPPORTED_LANGUAGE.typescript,
    installCommand: `npx opik-ts configure\n${VERCEL_AI_INSTALL}`,
    localInstallCommand: `npx opik-ts configure --use-local\n${VERCEL_AI_INSTALL}`,
    installTitle: "1. Install and configure Opik",
    installDescription: "Run this in the folder of your app.",
    docsLink: buildDocsUrl("/integrations/vercel-ai-sdk"),
  },
];

const ANTHROPIC_INDEX = INTEGRATIONS.findIndex(({ id }) => id === "anthropic");

// Next to the most used tools, in the first rows of the page.
const INTEGRATIONS_WITH_TYPESCRIPT = [
  ...INTEGRATIONS.slice(0, ANTHROPIC_INDEX + 1).map((integration) =>
    integration.id === "function-decorators"
      ? { ...integration, title: "Python SDK" }
      : integration,
  ),
  ...TYPESCRIPT_INTEGRATIONS,
  ...INTEGRATIONS.slice(ANTHROPIC_INDEX + 1),
];

export const getIntegrationsByCategory = (
  category: string,
  withTypeScript = false,
): Integration[] => {
  const integrations = withTypeScript
    ? INTEGRATIONS_WITH_TYPESCRIPT
    : INTEGRATIONS;

  if (category === INTEGRATION_CATEGORIES.ALL) {
    return integrations;
  }
  return integrations.filter(
    (integration) => integration.category === category,
  );
};

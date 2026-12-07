import { v7 } from "uuid";

import api, { SPANS_REST_ENDPOINT, TRACES_REST_ENDPOINT } from "@/api/api";
import { DEMO_PROMPT, DemoRun } from "@/integrations/demo-traces";
import { LOGS_SOURCE, SPAN_TYPE } from "@/types/traces";

export const logDemoRun = async (demoRun: DemoRun, projectName: string) => {
  const endTime = new Date();
  const startTime = new Date(endTime.getTime() - demoRun.durationMs);
  const traceId = v7();

  const shared = {
    project_name: projectName,
    name: demoRun.name,
    start_time: startTime.toISOString(),
    end_time: endTime.toISOString(),
    input: { messages: [{ role: "user", content: DEMO_PROMPT }] },
    output: {
      choices: [
        {
          index: 0,
          finish_reason: "stop",
          message: { role: "assistant", content: demoRun.answer },
        },
      ],
    },
    metadata: { model: demoRun.model, created_from: demoRun.provider },
    tags: [demoRun.provider],
    source: LOGS_SOURCE.sdk,
  };

  await api.post(`${TRACES_REST_ENDPOINT}batch`, {
    traces: [{ id: traceId, ...shared }],
  });
  await api.post(`${SPANS_REST_ENDPOINT}batch`, {
    spans: [
      {
        ...shared,
        id: v7(),
        trace_id: traceId,
        type: SPAN_TYPE.llm,
        model: demoRun.model,
        provider: demoRun.provider,
        usage: {
          prompt_tokens: demoRun.promptTokens,
          completion_tokens: demoRun.completionTokens,
          total_tokens: demoRun.promptTokens + demoRun.completionTokens,
        },
      },
    ],
  });
};

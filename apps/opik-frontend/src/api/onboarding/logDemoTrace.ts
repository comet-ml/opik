import { v7 } from "uuid";

import api, { SPANS_REST_ENDPOINT, TRACES_REST_ENDPOINT } from "@/api/api";
import { DemoTrace } from "@/integrations/demo-traces";
import { LOGS_SOURCE, SPAN_TYPE } from "@/types/traces";

export const logDemoTrace = async (demo: DemoTrace, projectName: string) => {
  const endTime = new Date();
  const startTime = new Date(endTime.getTime() - demo.durationMs);
  const traceId = v7();

  const shared = {
    project_name: projectName,
    name: demo.name,
    start_time: startTime.toISOString(),
    end_time: endTime.toISOString(),
    input: demo.input,
    output: demo.output,
    metadata: demo.metadata,
    tags: demo.tags,
    source: LOGS_SOURCE.sdk,
  };

  await api.post(`${TRACES_REST_ENDPOINT}batch`, {
    traces: [{ id: traceId, ...shared }],
  });
  await api.post(`${SPANS_REST_ENDPOINT}batch`, {
    spans: [
      {
        id: v7(),
        trace_id: traceId,
        type: SPAN_TYPE.llm,
        model: demo.model,
        provider: demo.provider,
        usage: demo.usage,
        ...shared,
      },
    ],
  });
};

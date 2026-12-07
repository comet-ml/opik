import { v7 } from "uuid";

import api, { SPANS_REST_ENDPOINT, TRACES_REST_ENDPOINT } from "@/api/api";
import { DemoRun } from "@/integrations/demo-traces";
import { LOGS_SOURCE } from "@/types/traces";

export const logDemoRun = async (demoRun: DemoRun, projectName: string) => {
  const runDurationMs = Math.max(
    ...demoRun.traces.map((t) => t.startOffsetMs + t.durationMs),
  );
  const runStart = Date.now() - runDurationMs;
  const toTimes = (offsetMs: number, durationMs: number) => ({
    start_time: new Date(runStart + offsetMs).toISOString(),
    end_time: new Date(runStart + offsetMs + durationMs).toISOString(),
  });

  const traces = [];
  const spans = [];

  for (const {
    spans: demoSpans,
    startOffsetMs,
    durationMs,
    ...trace
  } of demoRun.traces) {
    const traceId = v7();
    const spanIds = new Map(demoSpans.map((span) => [span.key, v7()]));

    traces.push({
      ...trace,
      id: traceId,
      project_name: projectName,
      source: LOGS_SOURCE.sdk,
      ...toTimes(startOffsetMs, durationMs),
    });

    for (const {
      key,
      parentKey,
      startOffsetMs: spanOffsetMs,
      durationMs: spanDurationMs,
      ...span
    } of demoSpans) {
      spans.push({
        ...span,
        id: spanIds.get(key),
        trace_id: traceId,
        ...(parentKey && { parent_span_id: spanIds.get(parentKey) }),
        project_name: projectName,
        source: LOGS_SOURCE.sdk,
        ...toTimes(spanOffsetMs, spanDurationMs),
      });
    }
  }

  await api.post(`${TRACES_REST_ENDPOINT}batch`, { traces });
  await api.post(`${SPANS_REST_ENDPOINT}batch`, { spans });
};

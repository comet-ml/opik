import { CostedSpan } from "@/lib/model-prices";
import { Span, Thread, Trace } from "@/types/traces";

export type CostBreakdownTarget =
  | { kind: "span"; span: CostedSpan }
  | {
      kind: "trace";
      projectId: string;
      traceId: string;
      cost?: number;
      spans?: Span[];
    }
  | { kind: "thread"; projectId: string; threadId: string; cost?: number };

export const spanCostTarget = (span: Span): CostBreakdownTarget => ({
  kind: "span",
  span,
});

export const traceCostTarget = (trace: Trace): CostBreakdownTarget => ({
  kind: "trace",
  projectId: trace.project_id,
  traceId: trace.id,
  cost: trace.total_estimated_cost,
});

export const threadCostTarget = (thread: Thread): CostBreakdownTarget => ({
  kind: "thread",
  projectId: thread.project_id,
  threadId: thread.id,
  cost: thread.total_estimated_cost,
});

export const costOfTarget = (target: CostBreakdownTarget) =>
  (target.kind === "span" ? target.span.total_estimated_cost : target.cost) ??
  0;

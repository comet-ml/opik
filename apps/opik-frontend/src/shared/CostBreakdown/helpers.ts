import { UseSpansListParams } from "@/api/traces/useSpansList";
import { COLUMN_TYPE } from "@/types/shared";
import { Filter } from "@/types/filters";

export const COSTED_SPANS_LIMIT = 1000;
export const COST_SPANS_STALE_TIME = 60 * 1000;

export const COSTED_FILTER: Filter = {
  id: "",
  field: "total_estimated_cost",
  type: COLUMN_TYPE.cost,
  operator: ">",
  value: 0,
};

const UNUSED_SPAN_FIELDS = [
  "input",
  "output",
  "feedback_scores",
  "comments",
  "tags",
  "error_info",
];

export const costedSpansParams = (
  projectId: string,
  traceId: string,
): UseSpansListParams => ({
  projectId,
  traceId,
  filters: [COSTED_FILTER],
  exclude: UNUSED_SPAN_FIELDS,
  truncate: true,
  stripAttachments: true,
  page: 1,
  size: COSTED_SPANS_LIMIT,
});

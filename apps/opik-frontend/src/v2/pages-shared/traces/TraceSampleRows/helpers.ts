import { Trace } from "@/types/traces";
import { formatDate, formatRelativeDateTime } from "@/lib/date";
import { TraceSampleRowsVariant } from "@/v2/pages-shared/traces/TraceSampleRows/styles";

// Two-digit hour, as in the Topics design ("Yesterday, 09:45 AM").
const COMPACT_TIME_FORMAT = "hh:mm A";

export const getTraceSampleDate = (
  trace: Trace,
  variant: TraceSampleRowsVariant,
) =>
  variant === "compact"
    ? formatRelativeDateTime(trace.start_time, true, COMPACT_TIME_FORMAT)
    : formatDate(trace.last_updated_at);

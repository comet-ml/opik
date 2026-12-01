import { Trace } from "@/types/traces";
import { formatDate, formatRelativeDateTime } from "@/lib/date";
import { TraceSampleRowsVariant } from "@/v2/pages-shared/traces/TraceSampleRows/styles";

export const getTraceSampleDate = (
  trace: Trace,
  variant: TraceSampleRowsVariant,
) =>
  variant === "compact"
    ? // Two-digit hour, as in the Topics design ("Yesterday, 09:45 AM").
      formatRelativeDateTime(trace.start_time, true, "hh:mm A")
    : formatDate(trace.last_updated_at);

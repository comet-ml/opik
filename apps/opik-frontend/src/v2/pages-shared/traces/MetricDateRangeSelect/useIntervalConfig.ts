import { useMemo } from "react";
import {
  DateRangeSerializedValue,
  isDateRangePreset,
} from "@/shared/DateRangeSelect";
import { calculateIntervalConfig } from "./utils";

// The bounds of a saved range. A ready-made one moves with the clock; picked days are fixed, because a range that ends
// today ends at the current time and would ask for new data on every redraw.
export const useIntervalConfig = (value: DateRangeSerializedValue) => {
  const fixed = useMemo(() => calculateIntervalConfig(value), [value]);

  return isDateRangePreset(value) ? calculateIntervalConfig(value) : fixed;
};

import { useCallback, useMemo } from "react";
import { DateRangeValue, getRangePreset } from "@/shared/DateRangeSelect";
import {
  calculateIntervalType,
  calculateIntervalStartAndEnd,
  getMetricsDateLimits,
  parseDateRangeFromState,
  serializeDateRange,
} from "./utils";
import { INTERVAL_TYPE } from "@/api/projects/useProjectMetric";
import { DATE_RANGE_PRESET_ALLTIME, DEFAULT_DATE_PRESET } from "./constants";
import { DateRangePreset } from "@/shared/DateRangeSelect";

type UseMetricDateRangeCoreProps = {
  value: string;
  setValue: (value: string) => void;
  defaultValue?: DateRangePreset;
  minDate?: Date;
  maxDate?: Date;
};

export type UseMetricDateRangeOptions = Omit<
  UseMetricDateRangeCoreProps,
  "value" | "setValue"
>;

export const useMetricDateRangeCore = ({
  value,
  setValue,
  defaultValue = DEFAULT_DATE_PRESET,
  minDate: customMinDate,
  maxDate: customMaxDate,
}: UseMetricDateRangeCoreProps) => {
  const dateRange = useMemo(() => {
    const limits = getMetricsDateLimits();
    return parseDateRangeFromState(
      value,
      customMinDate ?? limits.minDate,
      customMaxDate ?? limits.maxDate,
      defaultValue,
    );
  }, [value, customMinDate, customMaxDate, defaultValue]);

  const handleDateRangeChange = useCallback(
    (newRange: DateRangeValue) => {
      setValue(serializeDateRange(newRange));
    },
    [setValue],
  );

  const isAllTime = useMemo(() => {
    return getRangePreset(dateRange) === DATE_RANGE_PRESET_ALLTIME;
  }, [dateRange]);

  const interval: INTERVAL_TYPE = useMemo(
    () => calculateIntervalType(dateRange),
    [dateRange],
  );

  // Picked days that end today end at the current time, so they are fixed until another range is picked. A ready-made
  // range has no end and moves with the clock while the page stays open.
  const pickedBounds = useMemo(
    () => calculateIntervalStartAndEnd(dateRange),
    [dateRange],
  );
  const { intervalStart, intervalEnd } = isAllTime
    ? { intervalStart: undefined, intervalEnd: undefined }
    : dateRange.preset
      ? calculateIntervalStartAndEnd(dateRange)
      : pickedBounds;

  // Read on every redraw, so a page left open can also pick the new day.
  const limits = getMetricsDateLimits();

  return {
    dateRange,
    handleDateRangeChange,
    interval,
    intervalStart,
    intervalEnd,
    minDate: customMinDate ?? limits.minDate,
    maxDate: customMaxDate ?? limits.maxDate,
  };
};

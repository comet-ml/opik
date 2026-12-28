import { useCallback, useMemo } from "react";
import { DateRangeValue, getRangePreset } from "@/shared/DateRangeSelect";
import {
  calculateIntervalType,
  calculateIntervalStartAndEnd,
  getMetricsDateLimits,
  getUtcToday,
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
  // Changes once a day, so a page left open can also pick the new day.
  const today = getUtcToday().getTime();
  const { minDate, maxDate } = useMemo(() => {
    const limits = getMetricsDateLimits(today);
    return {
      minDate: customMinDate ?? limits.minDate,
      maxDate: customMaxDate ?? limits.maxDate,
    };
  }, [today, customMinDate, customMaxDate]);

  const dateRange = useMemo(
    () => parseDateRangeFromState(value, minDate, maxDate, defaultValue),
    [value, minDate, maxDate, defaultValue],
  );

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

  // Not memoized: "Past 24 hours" moves with the clock while the page stays open.
  const { intervalStart, intervalEnd } = isAllTime
    ? { intervalStart: undefined, intervalEnd: undefined }
    : calculateIntervalStartAndEnd(dateRange);

  return {
    dateRange,
    handleDateRangeChange,
    interval,
    intervalStart,
    intervalEnd,
    minDate,
    maxDate,
  };
};

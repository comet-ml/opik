import { useCallback, useMemo } from "react";
import dayjs from "dayjs";
import { DateRangeValue, getRangePreset } from "@/shared/DateRangeSelect";
import {
  calculateIntervalType,
  calculateIntervalStartAndEnd,
  parseDateRangeFromState,
  serializeDateRange,
} from "./utils";
import { INTERVAL_TYPE } from "@/api/projects/useProjectMetric";
import {
  getMinMetricsDate,
  getMaxMetricsDate,
  DATE_RANGE_PRESET_ALLTIME,
  DEFAULT_DATE_PRESET,
} from "./constants";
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
  minDate = getMinMetricsDate(),
  maxDate = getMaxMetricsDate(),
}: UseMetricDateRangeCoreProps) => {
  // Ready-made ranges move on at midnight. Picked days stay until others are picked.
  const day = value.includes(",") ? "" : dayjs().format("YYYY-MM-DD");
  const dateRange = useMemo(
    () => parseDateRangeFromState(value, minDate, maxDate, defaultValue),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [value, defaultValue, day],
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

  const { intervalStart, intervalEnd } = useMemo(() => {
    if (isAllTime) {
      return { intervalStart: undefined, intervalEnd: undefined };
    }
    return calculateIntervalStartAndEnd(dateRange);
  }, [dateRange, isAllTime]);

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

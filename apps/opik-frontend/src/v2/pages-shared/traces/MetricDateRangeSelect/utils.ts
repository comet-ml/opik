import { INTERVAL_TYPE } from "@/api/projects/useProjectMetric";
import {
  DateRangeValue,
  getPresetDateRange,
  getRangePreset,
  isDateRangePreset,
  DateRangePreset,
  DateRangeSerializedValue,
} from "@/shared/DateRangeSelect";
import dayjs from "dayjs";
import { DATE_RANGE_PRESET_ALLTIME, DEFAULT_DATE_PRESET } from "./constants";

export const serializeDateForURL = (date: Date): string => {
  return dayjs(date).format("YYYY-MM-DD");
};

export const parseDateFromState = (dateString: string): Date => {
  return dayjs(dateString, "YYYY-MM-DD").toDate();
};

// A function, not constants: a tab can stay open past midnight.
export const getMetricsDateLimits = () => ({
  minDate: dayjs().startOf("day").subtract(1, "year").toDate(),
  maxDate: dayjs().endOf("day").toDate(),
});

export const serializeDateRange = (range: DateRangeValue): string => {
  const preset = getRangePreset(range);
  if (preset) {
    return preset;
  }
  return `${serializeDateForURL(range.from)},${serializeDateForURL(range.to)}`;
};

export const parseDateRangeFromState = (
  value: string,
  minDate: Date,
  maxDate: Date,
  defaultValue: DateRangePreset = DEFAULT_DATE_PRESET,
): DateRangeValue => {
  if (!value) {
    return getPresetDateRange(defaultValue);
  }

  if (isDateRangePreset(value)) {
    return getPresetDateRange(value);
  }

  if (!value.includes(",")) {
    return getPresetDateRange(defaultValue);
  }

  const [fromStr, toStr] = value.split(",");
  try {
    const from = parseDateFromState(fromStr);
    const to = parseDateFromState(toStr);

    if (!dayjs(from).isValid() || !dayjs(to).isValid()) {
      return getPresetDateRange(defaultValue);
    }

    const parsedRange = { from, to };

    if (dayjs(from).isBefore(minDate) || dayjs(to).isAfter(maxDate)) {
      return getPresetDateRange(defaultValue);
    }

    return parsedRange;
  } catch {
    return getPresetDateRange(defaultValue);
  }
};

export const calculateIntervalType = (
  dateRange: DateRangeValue,
): INTERVAL_TYPE => {
  const daysDiff = dayjs(dateRange.to).diff(dayjs(dateRange.from), "days");

  if (daysDiff <= 3) {
    return INTERVAL_TYPE.HOURLY;
  }

  if (daysDiff <= 30) {
    return INTERVAL_TYPE.DAILY;
  }

  return INTERVAL_TYPE.WEEKLY;
};

export const calculateIntervalStartAndEnd = (
  dateRange: DateRangeValue,
): { intervalStart: string; intervalEnd: string | undefined } => {
  const daysDiff = dayjs(dateRange.to).diff(dayjs(dateRange.from), "days");
  const startOf = daysDiff <= 1 ? "hour" : "day";

  const isEndDateToday = dayjs(dateRange.to).isSame(dayjs(), "day");
  const preset = getRangePreset(dateRange);
  const isPresetRange = preset && preset !== DATE_RANGE_PRESET_ALLTIME;

  let endTime: dayjs.Dayjs | undefined;
  let startTime: dayjs.Dayjs;

  if (isPresetRange) {
    endTime = undefined;
    startTime = dayjs()
      .utc()
      .subtract(daysDiff || 1, "days")
      .startOf(startOf);
  } else if (isEndDateToday) {
    endTime = dayjs().utc();
    startTime = endTime.subtract(daysDiff || 1, "days").startOf(startOf);
  } else {
    endTime = dayjs(dateRange.to).utc().endOf("day");
    startTime = dayjs(dateRange.from).utc().startOf(startOf);
  }

  return {
    intervalStart: startTime.format(),
    intervalEnd: endTime?.format(),
  };
};

export const calculateIntervalConfig = (
  dateRange: DateRangeSerializedValue,
): {
  interval: INTERVAL_TYPE;
  intervalStart: string | undefined;
  intervalEnd: string | undefined;
} => {
  const safeRange =
    typeof dateRange === "string" ? dateRange : DEFAULT_DATE_PRESET;

  const { minDate, maxDate } = getMetricsDateLimits();
  const parsedDateRange = parseDateRangeFromState(
    safeRange,
    minDate,
    maxDate,
    DEFAULT_DATE_PRESET,
  );

  const isAllTime =
    getRangePreset(parsedDateRange) === DATE_RANGE_PRESET_ALLTIME;
  const interval = calculateIntervalType(parsedDateRange);

  if (isAllTime) {
    return {
      interval,
      intervalStart: undefined,
      intervalEnd: undefined,
    };
  }

  const { intervalStart, intervalEnd } =
    calculateIntervalStartAndEnd(parsedDateRange);

  return {
    interval,
    intervalStart,
    intervalEnd,
  };
};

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
import utc from "dayjs/plugin/utc";
import { DATE_RANGE_PRESET_ALLTIME, DEFAULT_DATE_PRESET } from "./constants";

dayjs.extend(utc);

export const serializeDateForURL = (date: Date): string => {
  return dayjs(date).format("YYYY-MM-DD");
};

export const parseDateFromState = (dateString: string): Date => {
  return dayjs(dateString, "YYYY-MM-DD").toDate();
};

// The day it is now in UTC, as the calendar holds it: midnight in the browser's time zone.
export const getUtcToday = (): Date =>
  parseDateFromState(dayjs().utc().format("YYYY-MM-DD"));

export const getMetricsDateLimits = (today: Date | number) => ({
  minDate: dayjs(today).subtract(1, "year").toDate(),
  maxDate: dayjs(today).toDate(),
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

    // A link made ahead of UTC can name a day that has not begun in UTC yet.
    const lastLinkDate = dayjs(maxDate).add(1, "day");
    if (dayjs(from).isBefore(minDate) || dayjs(to).isAfter(lastLinkDate)) {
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

const toUtcDay = (calendarDay: Date) =>
  dayjs.utc(serializeDateForURL(calendarDay));

export const calculateIntervalStartAndEnd = (
  dateRange: DateRangeValue,
): { intervalStart: string; intervalEnd: string | undefined } => {
  const preset = getRangePreset(dateRange);

  if (preset && preset !== DATE_RANGE_PRESET_ALLTIME) {
    const daysDiff = dayjs(dateRange.to).diff(dayjs(dateRange.from), "days");
    const startTime = dayjs()
      .utc()
      .subtract(daysDiff || 1, "days")
      .startOf(daysDiff <= 1 ? "hour" : "day");

    return { intervalStart: startTime.format(), intervalEnd: undefined };
  }

  // A picked day is a UTC day, like the bars of a daily chart, so a link shows the same data in every time zone.
  const startTime = toUtcDay(dateRange.from);
  const endTime = toUtcDay(dateRange.to).endOf("day");
  // A range that includes now has no end, so new data keeps coming in. One that has not begun needs its end: the
  // backend rejects a start later than now without one.
  const now = dayjs();
  const isOpenEnded =
    Boolean(preset) || (endTime.isAfter(now) && !startTime.isAfter(now));

  return {
    intervalStart: startTime.format(),
    intervalEnd: isOpenEnded ? undefined : endTime.format(),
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

  const { minDate, maxDate } = getMetricsDateLimits(getUtcToday());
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

import compact from "lodash/compact";
import dayjs from "dayjs";
import { TopicStats } from "@/types/topics";
import { formatDate } from "@/lib/date";
import {
  NO_CHANGE_REASON,
  TopicTrend,
} from "@/v2/pages/TopicsPage/helpers/trend";

export const formatTopicDate = (day: string) =>
  formatDate(day, { format: "MMM DD" });

const MINUTES_PER_HOUR = 60;
const MINUTES_PER_DAY = 24 * MINUTES_PER_HOUR;

// The design's short form, which getTimeFromNow ("1 hour ago") does not give.
export const formatUpdatedAgo = (time: string, now = Date.now()) => {
  const minutes = Math.max(0, dayjs(now).diff(time, "minute"));
  if (minutes < 1) return "just now";
  if (minutes < MINUTES_PER_HOUR) return `${minutes}m ago`;
  if (minutes < MINUTES_PER_DAY) {
    return `${Math.floor(minutes / MINUTES_PER_HOUR)}h ago`;
  }
  return `${Math.floor(minutes / MINUTES_PER_DAY)}d ago`;
};

// The nightly update runs once a day, so a list older than two days missed at least one night.
const STALE_AFTER_HOURS = 48;

export const isTopicsStale = (lastRunAt: string, now = Date.now()) =>
  dayjs(now).diff(lastRunAt, "hour") >= STALE_AFTER_HOURS;

export const STALE_TOPICS_HINT =
  "Topics update every night, but an update can be skipped or fail, for example when the project has too few traces in the last 30 days. Until the next update, new traces go into the current topics.";

export const formatShareChip = (share: number) => {
  const percent = share * 100;
  return percent > 0 && percent < 1 ? "<1%" : `${Math.round(percent)}%`;
};

export const formatTraceCount = (count: number) =>
  count.toLocaleString("en-US");

export const formatTraces = (count: number) =>
  `${formatTraceCount(count)} ${count === 1 ? "trace" : "traces"}`;

export const getPointsSign = (rounded: number) => {
  if (rounded > 0) return "+";
  if (rounded < 0) return "−";
  return "±";
};

// The weekly change in whole points: "+12pp", "−3pp", "±0pp".
export const formatPoints = (points: number) => {
  const rounded = Math.round(points);
  return `${getPointsSign(rounded)}${Math.abs(rounded)}pp`;
};

// What the panel says instead of a weekly change.
export const NO_CHANGE_TEXT: Record<NO_CHANGE_REASON, string> = {
  [NO_CHANGE_REASON.tooYoung]: "Shows after 14 days of data",
  [NO_CHANGE_REASON.noRecentTraces]: "No traces in the last 7 days",
  [NO_CHANGE_REASON.tooFewTraces]: "Too few traces to compare weeks",
};

const TILE_CHANGE_MIN_POINTS = 5;

// The rule is on the whole points the tile shows, so a tile never shows "↑5pp".
export const getTileChangePoints = (trend?: TopicTrend) => {
  const points = trend?.sharePoints ?? null;
  if (points === null) return null;
  const rounded = Math.round(Math.abs(points));
  return rounded > TILE_CHANGE_MIN_POINTS ? Math.sign(points) * rounded : null;
};

export const formatTileChange = (trend?: TopicTrend) => {
  const points = getTileChangePoints(trend);
  if (points === null) return null;
  return `${points > 0 ? "↑" : "↓"}${Math.abs(points)}pp`;
};

// The hover card shows the tile's change, or why there is none.
export const formatShareChange = (trend?: TopicTrend) =>
  formatTileChange(trend) ??
  (trend?.noChange ? NO_CHANGE_TEXT[trend.noChange] : null);

// The button's label replaces its content for a screen reader, so it says what the tile shows.
export const describeTopicTile = (
  topic: TopicStats,
  position: number,
  trend?: TopicTrend,
) => {
  const change = getTileChangePoints(trend);
  return compact([
    `${position}. ${topic.name}`,
    topic.is_new && "new",
    `${formatShareChip(topic.share)} share`,
    change &&
      `share ${change > 0 ? "up" : "down"} ${Math.abs(change)} points in the last 7 days`,
    `first seen ${formatTopicDate(topic.born)}`,
  ]).join(", ");
};

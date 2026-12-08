import dayjs from "dayjs";

// Whole days between two UTC days ("YYYY-MM-DD").
export const getDaysBetween = (from: string, to: string) =>
  dayjs(to).diff(from, "day");

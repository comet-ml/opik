import { describe, expect, it } from "vitest";
import {
  makeProjectTopics,
  makeSeries,
  makeTopic,
} from "@/v2/pages/TopicsPage/__fixtures__/topics";
import {
  getQuietSince,
  getProjectTrendWindow,
  getTopicTrend,
  getTopicTrends,
  NO_CHANGE_REASON,
} from "./trend";

// 7 days of the same count.
const week = (count: number) => Array<number>(7).fill(count);

// A topic's trend with the earlier 7 days, the last 7 days and today given per day; `total` are all the project's
// traces on each of the same days. The fixture's series ends on Nov 04, so the earlier week starts on Oct 21.
const trendOf = ({
  before,
  last,
  today = 0,
  total = { before: 100, last: 100 },
  born = "2026-10-01",
  isNew,
  labelledFrom,
  days = 30,
}: {
  before: number;
  last: number;
  today?: number;
  total?: { before: number; last: number };
  born?: string;
  isNew?: boolean;
  labelledFrom?: string;
  days?: number;
}) => {
  const series = makeSeries([...week(before), ...week(last), today]).slice(
    -days,
  );
  const window = getProjectTrendWindow({
    days: series.map(({ day }) => day),
    dayTotals: [
      ...Array<number>(15).fill(100),
      ...week(total.before),
      ...week(total.last),
      1000,
    ].slice(-days),
    labelledFrom,
  });
  return getTopicTrend({ series, born, isNew }, window);
};

describe("getTopicTrend", () => {
  it("gives the share's change in points, last 7 full days against the 7 before", () => {
    // 10% of the earlier week, 30% of the last one.
    const trend = trendOf({ before: 10, last: 30 });
    expect(trend.sharePoints).toBeCloseTo(20);
    expect(trend.noChange).toBeNull();
  });

  it("leaves today out of both weeks", () => {
    expect(trendOf({ before: 10, last: 10, today: 500 })).toEqual(
      trendOf({ before: 10, last: 10 }),
    );
  });

  it("can fall while the traces grow", () => {
    // 20 of 100 a day, then 30 of 300 a day: more traces, a smaller share.
    const trend = trendOf({
      before: 20,
      last: 30,
      total: { before: 100, last: 300 },
    });
    expect(trend.sharePoints).toBeCloseTo(-10);
  });

  describe("no change, and why", () => {
    it.each([
      ["a series shorter than 15 days", { days: 14 }],
      [
        "labelling started after the earlier week's first day",
        { labelledFrom: "2026-10-22" },
      ],
      ["no traces in the earlier week", { total: { before: 0, last: 100 } }],
      ["a topic born after that day and not new", { born: "2026-10-22" }],
    ])("is too young with %s", (_, params) => {
      expect(trendOf({ before: 10, last: 10, ...params }).noChange).toBe(
        NO_CHANGE_REASON.tooYoung,
      );
    });

    it("says the project has no traces in the last 7 days", () => {
      expect(
        trendOf({ before: 10, last: 0, total: { before: 100, last: 0 } })
          .noChange,
      ).toBe(NO_CHANGE_REASON.noRecentTraces);
    });

    it("says a new topic is new this week", () => {
      expect(
        trendOf({ before: 0, last: 10, born: "2026-10-30", isNew: true })
          .noChange,
      ).toBe(NO_CHANGE_REASON.newTopic);
    });

    it("says the project is too young before a new topic is new", () => {
      expect(
        trendOf({
          before: 0,
          last: 10,
          born: "2026-10-30",
          isNew: true,
          labelledFrom: "2026-10-25",
        }).noChange,
      ).toBe(NO_CHANGE_REASON.tooYoung);
    });

    it("needs 20 traces in the two weeks", () => {
      // 19 traces: 1 a day in the earlier week, 12 on one day of the last week.
      const series = makeSeries([...week(1), 12, 0, 0, 0, 0, 0, 0, 0]);
      const nineteen = getTopicTrend(
        { series, born: "2026-10-01" },
        getProjectTrendWindow({
          days: series.map(({ day }) => day),
          dayTotals: Array<number>(30).fill(100),
        }),
      );
      expect(nineteen.noChange).toBe(NO_CHANGE_REASON.tooFewTraces);
      expect(trendOf({ before: 1, last: 2 }).noChange).toBeNull();
    });

    it("has a change when the topic was born on the earlier week's first day", () => {
      expect(
        trendOf({ before: 10, last: 10, born: "2026-10-21" }).noChange,
      ).toBeNull();
    });
  });
});

describe("getTopicTrends", () => {
  it("gives each topic its trend by id, Other in the totals", () => {
    const data = makeProjectTopics({
      topics: [
        makeTopic({
          id: "a",
          series: makeSeries([...week(10), ...week(30), 0]),
        }),
      ],
      other: { series: makeSeries([...week(90), ...week(70), 0]) },
    });
    const trends = getTopicTrends(data);
    expect(Object.keys(trends)).toEqual(["a"]);
    expect(trends.a.sharePoints).toBeCloseTo(20);
  });
});

describe("getQuietSince", () => {
  const days = makeSeries([]).map(({ day }) => day);

  it("is the last day with traces when the last 7 days and today have none", () => {
    const totals = [
      ...Array<number>(20).fill(5),
      3,
      ...Array<number>(9).fill(0),
    ];
    expect(getQuietSince(totals, days)).toBe(days[20]);
  });

  it("is null with a trace today or in the last 7 days", () => {
    expect(getQuietSince([...Array<number>(29).fill(0), 1], days)).toBeNull();
    expect(
      getQuietSince(
        [...Array<number>(23).fill(0), 1, ...Array<number>(6).fill(0)],
        days,
      ),
    ).toBeNull();
  });

  it("is null with no traces in the window", () => {
    expect(getQuietSince(Array<number>(30).fill(0), days)).toBeNull();
  });
});

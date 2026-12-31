import { CHECKS, number, readableDate } from "./oort-report.mjs";

const signed = (n) => `${n > 0 ? "+" : "−"}${number(Math.abs(n))}`;

export function changesSince(before, report) {
  return CHECKS.map(({ check, label }) => {
    const change = report.totals[check] - before.totals[check];
    const parts = Object.fromEntries(report.breakdown[check].parts);
    for (const [part, n] of before.breakdown[check].parts)
      parts[part] = (parts[part] ?? 0) - n;
    const [part, inPart] =
      Object.entries(parts).sort(
        ([a, n], [b, m]) => (m - n) * Math.sign(change) || a.localeCompare(b),
      )[0] ?? [];
    return { label, change, part, inPart };
  })
    .filter(({ change }) => change)
    .sort((a, b) => Math.abs(b.change) - Math.abs(a.change));
}

export function changesTable(before, report) {
  const changes = changesSince(before, report);
  return [
    `| Since ${readableDate(before.date)} | Change | Mostly in |`,
    "| --- | ---: | --- |",
    ...(changes.length
      ? [
          ...changes.map(
            ({ label, change, part, inPart }) =>
              `| ${label} | ${signed(change)} | ${part} (${signed(inPart)}) |`,
          ),
          `| **All kinds** | **${report.total === before.total ? 0 : signed(report.total - before.total)}** | |`,
        ]
      : ["| Nothing changed | 0 | |"]),
  ].join("\n");
}

export function slackMessage(before, report, dashboardsUrl) {
  const difference = report.total - before.total;
  const moved = difference
    ? `${difference < 0 ? "down" : "up"} by ${number(Math.abs(difference))}, to`
    : "still";
  const changes = changesSince(before, report);
  const biggest = (name, change) =>
    change
      ? [
          `${name}: ${change.label.toLowerCase()} (${signed(change.change)}), mostly in ${change.part}.`,
        ]
      : [];
  return [
    `*Design drift since ${readableDate(before.date)}:*`,
    `${moved} ${number(report.total)} places that don't follow our design system.`,
    ...biggest(
      "Biggest drop",
      changes.find(({ change }) => change < 0),
    ),
    ...biggest(
      "Biggest rise",
      changes.find(({ change }) => change > 0),
    ),
    `<${dashboardsUrl}|See the dashboards>`,
  ].join(" ");
}

// The newest report that is at least a week old. In the first week there is
// none, and then it's the oldest one.
export async function reportToCompareWith(report, projectId, call) {
  const find = async (options) => {
    const { content } = await call(
      `/v1/private/traces?${new URLSearchParams({
        project_id: projectId,
        size: 1,
        filters: JSON.stringify([
          { field: "tags", operator: "contains", value: report.method },
        ]),
        ...options,
      })}`,
      { method: "GET" },
    );
    return content[0]?.metadata;
  };
  // GitHub starts scheduled jobs a bit earlier or later each time, so this
  // takes in the whole day a week ago.
  const endOfThatDay = new Date(report.date);
  endOfThatDay.setUTCDate(endOfThatDay.getUTCDate() - 6);
  return (
    (await find({ to_time: endOfThatDay.toISOString() })) ??
    (await find({
      sorting: JSON.stringify([{ field: "start_time", direction: "ASC" }]),
    })) ??
    report
  );
}

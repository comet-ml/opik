import { CHECKS, number, readableDate } from "./oort-report.mjs";

const TOP_PARTS = 3;
const FIRST_TABLE = /^\|.*(?:\n\|.*)*/m;

function noticedParts(report) {
  const places = {};
  for (const { check, noticed } of CHECKS) {
    if (!noticed) continue;
    for (const [part, n] of report.breakdown[check].parts) {
      if (part !== "Shared parts") places[part] = (places[part] ?? 0) + n;
    }
  }
  return Object.entries(places)
    .sort(([a, n], [b, m]) => m - n || a.localeCompare(b))
    .slice(0, TOP_PARTS);
}

function table(firstColumn, date, rows) {
  return [
    `| ${firstColumn} | Places on ${readableDate(date)} |`,
    "| --- | ---: |",
    ...rows.map(([name, n]) => `| ${name} | ${number(n)} |`),
  ].join("\n");
}

// The job finds a table by its widget's title. Renaming the widget in Opik
// stops its updates, renaming the dashboard doesn't.
export function tablesOf(report) {
  return {
    "Where most of them are": table(
      "Part of Opik",
      report.date,
      noticedParts(report),
    ),
    "Folders with the most": table(
      "Folder",
      report.date,
      report.top_folders.map(([folder, n]) => [`\`${folder}\``, n]),
    ),
  };
}

export function withTables(config, tables) {
  const found = new Set();
  const updateWidget = (widget) => {
    const content = widget.config?.content;
    if (!Object.hasOwn(tables, widget.title) || !FIRST_TABLE.test(content))
      return widget;
    found.add(widget.title);
    return {
      ...widget,
      config: {
        ...widget.config,
        content: content.replace(FIRST_TABLE, () => tables[widget.title]),
      },
    };
  };
  const sections = config.sections.map((section) => ({
    ...section,
    widgets: section.widgets.map(updateWidget),
  }));
  return { config: { ...config, sections }, found };
}

export async function refreshTables(report, projectName, call) {
  const tables = tablesOf(report);
  const missing = new Set(Object.keys(tables));
  const { id } = await call("/v1/private/projects/retrieve", {
    method: "POST",
    body: JSON.stringify({ name: projectName }),
  });
  // The API calls a project's own dashboards "insights views".
  const { content: dashboards } = await call(
    `/v1/private/insights-views?project_id=${id}&size=100`,
    { method: "GET" },
  );
  for (const dashboard of dashboards) {
    const { config, found } = withTables(dashboard.config, tables);
    if (!found.size) continue;
    await call(`/v1/private/insights-views/${dashboard.id}`, {
      method: "PATCH",
      body: JSON.stringify({ config: { ...config, lastModified: Date.now() } }),
    });
    found.forEach((title) => missing.delete(title));
  }
  if (missing.size) {
    throw new Error(
      `no dashboard has a table called ${[...missing].map((title) => `"${title}"`).join(" or ")}`,
    );
  }
}

export const tableView = {
  view: {
    type: "html",
    engine_version: 1,
    libraries: ["table"],
    inputs: { cost: { kind: "query", query_id: "q-cost" } },
    html: '<div id="table"></div><script>onViewData(function (d) { opikTable("#table", { rows: d.cost, search: true }); })</script>',
  },
  data: {
    cost: [
      { model: "<img src=x onerror=alert(1)>", usd: 3 },
      { model: "gpt-4o", usd: 12.4 },
      { model: "claude", usd: 7 },
    ],
  },
};

export const pagedView = {
  view: {
    ...tableView.view,
    html: '<div id="table"></div><script>onViewData(function (d) { opikTable("#table", { rows: d.cost, pageSize: 5, pageSizeMenu: true, columns: [{ key: "model" }, { key: "ms", type: "duration" }, { key: "usd", type: "cost" }] }); })</script>',
  },
  data: {
    cost: Array.from({ length: 12 }, (_, i) => ({
      model: `model-${i}`,
      ms: 1264.1 + i,
      usd: i === 0 ? 0.004 : i * 0.29,
    })),
  },
};

export const plainTable =
  '<div id="table"></div><script>onViewData(function (d) { opikTable("#table", { rows: d.cost }); })</script>';

export const tableExample = (html: string, rows: unknown[]) => ({
  view: { ...tableView.view, html },
  data: { cost: rows },
});

export const many = (n: number) =>
  Array.from({ length: n }, (_, i) => ({ id: `row-${i}`, n: i }));

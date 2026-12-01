import { expect, loadHash, test, type Host } from "./support/helpers";

const chart = {
  view: {
    type: "html",
    engine_version: 1,
    libraries: ["vega"],
    inputs: { cost: { kind: "query", query_id: "q-cost" } },
    html: '<div id="chart" style="width:100%"></div><script>onViewData(function (d) { vegaEmbed("#chart", { width: "container", height: 120, data: { values: d.cost }, mark: "bar", encoding: { x: { field: "model", type: "nominal" }, y: { field: "usd", type: "quantitative" } } }); })</script>',
  },
  data: { cost: [{ model: "gpt-4o", usd: 12.4 }] },
};

const chartDrawn = (host: Host) =>
  expect
    .poll(
      () =>
        host.inView(() =>
          Boolean(document.querySelector("#chart svg path, #chart svg rect")),
        ),
      { timeout: 10_000 },
    )
    .toBe(true);

test("unknown engine version shows the error state", async ({ host, page }) => {
  await host.open(
    loadHash({
      view: { type: "html", engine_version: 99, html: "<p>x</p>", inputs: {} },
      data: {},
    }),
    { initialized: false },
  );
  await expect(page.locator(".ov-view .ov-error")).toContainText("version 99");
});

test("a declared library renders a chart", async ({ host }) => {
  await host.open(loadHash(chart));
  await chartDrawn(host);
  expect(await host.errors()).toEqual([]);
});

test("theme callback runs with the tokens set, on initialize and on a switch", async ({
  host,
  page,
}) => {
  await host.open(loadHash(chart));
  await host.render(
    '<p id="themes"></p><script>var seen = []; onViewTheme(function (theme) { seen.push(theme + ":" + getComputedStyle(document.documentElement).getPropertyValue("--ov-text-primary").trim()); document.getElementById("themes").textContent = seen.join(" | "); });</script>',
  );
  await host.waitInitialized();
  const before = await page.locator(".ov-view").getAttribute("data-theme");
  await page.getByTestId("theme-button").click();
  await expect
    .poll(() =>
      host.inView(
        () =>
          document.getElementById("themes")?.textContent?.split(" | ").length,
      ),
    )
    .toBe(2);
  const [first, second] = await host.inView(
    () => document.getElementById("themes")?.textContent?.split(" | ") ?? [],
  );
  expect(first).toMatch(new RegExp(`^${before}:#`));
  expect(second).toMatch(/:#/);
  expect(second.startsWith(`${before}`)).toBe(false);
  expect(first.split(":")[1]).not.toBe(second.split(":")[1]);
});

test("a failing callback registered after the data arrived does not stop the next one", async ({
  host,
}) => {
  await host.open(loadHash(chart));
  await host.render(
    '<p id="late">pending</p><script>setTimeout(function () { onViewData(function () { throw new Error("late callback"); }); onViewData(function (d) { document.getElementById("late").textContent = "got " + d.cost.length; }); }, 500);</script>',
  );
  await host.waitInitialized();
  await expect
    .poll(() => host.inView(() => document.getElementById("late")?.textContent))
    .toBe("got 1");
  await expect
    .poll(() => host.errors())
    .toContainEqual(expect.stringContaining("late callback"));
});

test("a library is fetched once across re-renders", async ({ host }) => {
  const vegaRequests = () =>
    host.requests.filter((r) => r.startsWith("finished") && r.includes("vega"))
      .length;
  await host.open(loadHash(chart));
  await chartDrawn(host);
  const afterChart = vegaRequests();
  expect(afterChart).toBeGreaterThan(0);
  await host.renderAgain();
  await chartDrawn(host);
  await host.renderAgain();
  await chartDrawn(host);
  expect(vegaRequests()).toBe(afterChart);
});

test("a chart sized to its container fills a box of fixed height and follows a resize", async ({
  host,
  page,
}) => {
  const fitted = {
    view: {
      ...chart.view,
      html: '<style>html[data-ov-fill], html[data-ov-fill] body, html[data-ov-fill] #chart { height: 100%; } #chart { width: 100%; height: 220px; } #chart svg { display: block; }</style><div id="chart"></div><script>onViewData(function (d) { vegaEmbed("#chart", { width: "container", height: "container", autosize: { type: "fit", contains: "padding" }, data: { values: d.cost }, mark: "bar", encoding: { x: { field: "model", type: "nominal" }, y: { field: "usd", type: "quantitative" } } }); })</script>',
    },
    data: chart.data,
  };
  const chartBox = () =>
    host.inView(() => {
      const box = (el: Element | null) => {
        const rect = el?.getBoundingClientRect();
        return [Math.round(rect?.width ?? 0), Math.round(rect?.height ?? 0)];
      };
      return {
        container: box(document.getElementById("chart")),
        svg: box(document.querySelector("#chart svg")),
        scrolls: document.documentElement.scrollHeight > innerHeight + 1,
      };
    });
  await host.open(`${loadHash(fitted)}&fill`);
  await chartDrawn(host);
  await expect.poll(async () => (await chartBox()).svg[1]).toBe(320);
  const filled = await chartBox();
  expect(filled.svg).toEqual(filled.container);
  expect(filled.scrolls).toBe(false);
  await page.setViewportSize({ width: 1000, height: 900 });
  await expect
    .poll(async () => (await chartBox()).svg[0])
    .toBeLessThan(filled.svg[0]);
  await expect
    .poll(async () => {
      const box = await chartBox();
      return box.svg.join() === box.container.join();
    })
    .toBe(true);
});

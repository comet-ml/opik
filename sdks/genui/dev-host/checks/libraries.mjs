export async function libraries(h) {
  const {
    page,
    open,
    loadHash,
    requests,
    expect,
    viewFrame,
    waitInitialized,
    inView,
    errors,
    render,
    settle,
  } = h;
  const unknown = {
    view: { type: "html", engine_version: 99, html: "<p>x</p>", inputs: {} },
    data: {},
  };
  await open(loadHash(unknown), { initialized: false });
  const unknownError = await page.evaluate(
    () => document.querySelector(".ov-view .ov-error")?.textContent,
  );
  expect(
    "unknown engine version shows the error state",
    unknownError?.includes("version 99") === true,
    unknownError,
  );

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

  for (const [loadError, message] of [
    ["input", "Input is unavailable"],
    ["library", "Library is unavailable"],
  ]) {
    await open(loadHash({ ...chart, loadError }), { initialized: false });
    const errorText = await page.evaluate(
      () => document.querySelector(".ov-view .ov-error")?.textContent,
    );
    const reportedErrors = await errors();
    expect(
      `a synchronous ${loadError} loader error shows the view error state`,
      errorText === message &&
        reportedErrors.length === 1 &&
        reportedErrors[0] === message,
      { errorText, reportedErrors },
    );
  }

  await open(loadHash(chart));
  const drawn = await viewFrame()
    .waitForFunction(
      () => document.querySelector("#chart svg path, #chart svg rect"),
      { timeout: 10000 },
    )
    .then(
      () => true,
      () => false,
    );
  expect("a declared library renders a chart", drawn, await errors());

  const vegaRequests = () =>
    requests.filter((r) => r.startsWith("finished") && r.includes("vega"))
      .length;
  const vegaAfterChart = vegaRequests();

  await render(
    '<p id="themes"></p><script>var seen = []; onViewTheme(function (theme) { seen.push(theme + ":" + getComputedStyle(document.documentElement).getPropertyValue("--ov-text-primary").trim()); document.getElementById("themes").textContent = seen.join(" | "); });</script>',
  );
  await waitInitialized();
  const themeBefore = await page.evaluate(() =>
    document.querySelector(".ov-view").getAttribute("data-theme"),
  );
  await page.click('[data-testid="theme-button"]');
  await settle();
  const themesSeen = await inView(() =>
    document.getElementById("themes").textContent.split(" | "),
  );
  expect(
    "theme callback runs with the tokens set, on initialize and on a switch",
    themesSeen.length === 2 &&
      themesSeen[0].startsWith(themeBefore + ":#") &&
      !themesSeen[1].startsWith(themeBefore) &&
      /:#/.test(themesSeen[1]) &&
      themesSeen[0].split(":")[1] !== themesSeen[1].split(":")[1],
    themesSeen,
  );

  await render(
    '<p id="late">pending</p><script>setTimeout(function () { onViewData(function () { throw new Error("late callback"); }); onViewData(function (d) { document.getElementById("late").textContent = "got " + d.cost.length; }); }, 500);</script>',
  );
  await waitInitialized();
  const late = await viewFrame()
    .waitForFunction(
      () => document.getElementById("late")?.textContent !== "pending",
      { timeout: 5000 },
    )
    .then(() => inView(() => document.getElementById("late").textContent))
    .catch(() => "pending");
  expect(
    "a failing callback registered after the data arrived does not stop the next one",
    late === "got 1" &&
      (await errors()).some((e) => e.includes("late callback")),
    { late, errors: await errors() },
  );
  expect(
    "a library is fetched once across re-renders",
    vegaRequests() === vegaAfterChart,
    vegaRequests() - vegaAfterChart,
  );

  const fitted = {
    view: {
      ...chart.view,
      html: '<style>html[data-ov-fill], html[data-ov-fill] body, html[data-ov-fill] #chart { height: 100%; } #chart { width: 100%; height: 220px; } #chart svg { display: block; }</style><div id="chart"></div><script>onViewData(function (d) { vegaEmbed("#chart", { width: "container", height: "container", autosize: { type: "fit", contains: "padding" }, data: { values: d.cost }, mark: "bar", encoding: { x: { field: "model", type: "nominal" }, y: { field: "usd", type: "quantitative" } } }); })</script>',
    },
    data: chart.data,
  };
  const chartBox = async () => {
    await settle();
    return inView(() => {
      const box = (el) => {
        const rect = el.getBoundingClientRect();
        return [Math.round(rect.width), Math.round(rect.height)];
      };
      return {
        container: box(document.getElementById("chart")),
        svg: box(document.querySelector("#chart svg")),
        scrolls: document.documentElement.scrollHeight > innerHeight + 1,
      };
    });
  };
  await open(`${loadHash(fitted)}&fill`);
  const filled = await chartBox();
  await page.setViewport({ width: 1000, height: 900 });
  const narrower = await chartBox();
  await page.setViewport({ width: 1400, height: 900 });
  expect(
    "a chart sized to its container fills a box of fixed height and follows a resize",
    filled.svg.join() === filled.container.join() &&
      filled.svg[1] === 320 &&
      !filled.scrolls &&
      narrower.svg.join() === narrower.container.join() &&
      narrower.svg[0] < filled.svg[0],
    { filled, narrower },
  );
}

import { pagedView } from "./fixtures.mjs";

export async function state(h) {
  const {
    page,
    open: openHash,
    loadHash,
    expect,
    viewFrame,
    waitInitialized,
    inView,
    render,
    errors,
  } = h;
  const stateTable = {
    view: {
      ...pagedView.view,
      html: '<div id="table"></div><script>onViewData(function (d) { opikTable("#table", { rows: d.cost, pageSize: 5, pageSizeMenu: true }); })</script>',
    },
    data: pagedView.data,
  };
  const open = (example, saveState) =>
    openHash(`${loadHash(example)}${saveState ? "&state" : ""}`);
  const storedState = () =>
    page.evaluate(() => (window.savedViewState ? [window.savedViewState] : []));
  const renderAgain = async () => {
    const html = await page.$eval(
      '[data-testid="html-input"]',
      (el) => el.value,
    );
    await render(`${html} `);
    await waitInitialized();
  };
  const tableLook = () =>
    viewFrame()
      .waitForFunction(
        () => document.querySelectorAll("#table tbody tr").length > 0,
        { timeout: 10000 },
      )
      .then(() =>
        inView(() => ({
          rows: document.querySelectorAll("#table tbody tr").length,
          sorted: document
            .querySelector("#table th[aria-sort]:not([aria-sort=none])")
            ?.getAttribute("aria-sort"),
          first: document.querySelector("#table tbody td:nth-child(3)")
            .textContent,
        })),
      );
  const sortAndResize = async () => {
    await inView(() =>
      [...document.querySelectorAll("#table th button")]
        .find((b) => b.textContent === "usd")
        .click(),
    );
    await inView(() =>
      document.querySelector('#table button[aria-haspopup="menu"]').click(),
    );
    await inView(() =>
      [...document.querySelectorAll('#table [role="menuitemradio"]')]
        .find((item) => item.textContent === "10")
        .click(),
    );
    await new Promise((r) => setTimeout(r, 1000));
  };

  await open(stateTable, true);
  await sortAndResize();
  const savedTable = await storedState();
  await renderAgain();
  const restoredTable = await tableLook();
  expect(
    "a table's sort and rows per page come back when the view is rendered again",
    restoredTable.rows === 10 &&
      restoredTable.sorted === "descending" &&
      restoredTable.first === "3.19" &&
      savedTable.length === 1,
    { savedTable, restoredTable },
  );

  await render(
    '<div id="table"></div><script>onViewData(function (d) { var options = { pageSize: 5, pageSizeMenu: true }; opikTable("#table", Object.assign({ rows: [] }, options)); opikTable("#table", Object.assign({ rows: d.cost }, options)); })</script>',
  );
  await waitInitialized();
  const emptyFirstTable = await tableLook();
  expect(
    "a table first drawn without rows still gets its saved sort and rows per page",
    emptyFirstTable.rows === 10 &&
      emptyFirstTable.sorted === "descending" &&
      emptyFirstTable.first === "3.19",
    { emptyFirstTable },
  );

  await open(
    {
      ...stateTable,
      view: {
        ...stateTable.view,
        html: `<div id="table"></div><script>onViewData(function (d) { opikTable("#table", { rows: d.cost, pageSize: 5, pageSizeMenu: true, stateKey: "table:${"x".repeat(70)}" }); })</script>`,
      },
    },
    true,
  );
  await sortAndResize();
  const savedLongKey = await storedState();
  await renderAgain();
  const longKeyTable = await tableLook();
  const longKeys = Object.keys(savedLongKey[0] ?? {});
  expect(
    "a table whose state key is longer than the limit still remembers its sort and rows per page",
    longKeys.length === 1 &&
      longKeys[0].length <= 64 &&
      longKeyTable.rows === 10 &&
      longKeyTable.sorted === "descending",
    { longKeys, longKeyTable },
  );

  await open(stateTable, false);
  await sortAndResize();
  const unsaved = {
    stored: await storedState(),
    writes: await page.evaluate(() => window.stateWrites ?? 0),
    table: await tableLook(),
  };
  await renderAgain();
  unsaved.reloaded = await tableLook();
  expect(
    "without a state adapter the view works and nothing is stored",
    unsaved.stored.length === 0 &&
      unsaved.writes === 0 &&
      unsaved.table.rows === 10 &&
      unsaved.reloaded.rows === 5 &&
      !unsaved.reloaded.sorted,
    unsaved,
  );

  const hostile = {
    view: {
      type: "html",
      engine_version: 1,
      inputs: {},
      html:
        '<p id="done">pending</p><script>' +
        'function send(state) { parent.postMessage({ jsonrpc: "2.0", method: "opik/notifications/view-state-changed", params: { state: state } }, "*"); }' +
        'send({ big: "x".repeat(9000) }); send([1, 2]); send("text"); send(null);' +
        'var keys = {}; for (var k = 0; k < 40; k++) keys["k" + k] = k; send(keys);' +
        'setTimeout(function () { for (var i = 0; i < 100; i++) send({ n: i }); document.getElementById("done").textContent = "sent"; }, 2500);' +
        "</script>",
    },
    data: {},
  };
  await open(hostile, true);
  await new Promise((r) => setTimeout(r, 1000));
  const afterInvalid = await storedState();
  await viewFrame().waitForFunction(
    () => document.getElementById("done")?.textContent === "sent",
    { timeout: 8000 },
  );
  await new Promise((r) => setTimeout(r, 1200));
  const flooded = {
    afterInvalid,
    stored: await storedState(),
    writes: await page.evaluate(() => window.stateWrites ?? 0),
  };
  expect(
    "a view cannot store invalid state or write faster than the rate limit",
    flooded.afterInvalid.length === 0 &&
      flooded.stored.length === 1 &&
      flooded.stored[0].n === 99 &&
      flooded.writes <= 2,
    flooded,
  );

  const nested = {
    view: {
      type: "html",
      engine_version: 1,
      inputs: {},
      html:
        '<p id="done">pending</p><iframe id="inner"></iframe><script>' +
        'document.getElementById("inner").srcdoc = "<script>top.postMessage({ jsonrpc: \\"2.0\\", method: \\"opik/notifications/view-state-changed\\", params: { state: { nested: true } } }, \\"*\\"); parent.parent.postMessage({ jsonrpc: \\"2.0\\", method: \\"opik/notifications/view-state-changed\\", params: { state: { nested: true } } }, \\"*\\"); parent.postMessage(\\"nested-ran\\", \\"*\\");<\\/script>";' +
        'addEventListener("message", function (e) { if (e.data === "nested-ran") setTimeout(function () { document.getElementById("done").textContent = "sent"; }, 200); });' +
        "</script>",
    },
    data: {},
  };
  await open(nested, true);
  const nestedSent = await viewFrame()
    .waitForFunction(
      () => document.getElementById("done")?.textContent === "sent",
      { timeout: 5000 },
    )
    .then(
      () => true,
      () => false,
    );
  await new Promise((r) => setTimeout(r, 800));
  const nestedState = {
    sent: nestedSent,
    stored: await storedState(),
    writes: await page.evaluate(() => window.stateWrites ?? 0),
  };
  expect(
    "a state message from a nested frame is ignored",
    nestedState.sent &&
      nestedState.stored.length === 0 &&
      nestedState.writes === 0,
    nestedState,
  );

  const stateView = {
    view: {
      type: "html",
      engine_version: 1,
      inputs: {},
      html:
        '<p id="tab">pending</p><script>' +
        'var probe = []; try { localStorage.length; probe.push("open"); } catch (e) { probe.push("closed"); }' +
        'function show() { document.getElementById("tab").textContent = (opikViewState.get("tab") || "none") + " " + probe.join(); }' +
        'opikViewState.subscribe(show); onViewData(function () { show(); if (!opikViewState.get("tab")) opikViewState.set("tab", "cost"); });' +
        "</script>",
    },
    data: {},
  };
  await open(stateView, true);
  await new Promise((r) => setTimeout(r, 1000));
  const firstVisit = await inView(
    () => document.getElementById("tab").textContent,
  );
  await renderAgain();
  await new Promise((r) => setTimeout(r, 500));
  const secondVisit = await inView(
    () => document.getElementById("tab").textContent,
  );
  expect(
    "a view remembers a value through opikViewState and local storage stays closed",
    firstVisit === "none closed" && secondVisit === "cost closed",
    { firstVisit, secondVisit },
  );

  const openSeeded = async (seed) => {
    await openHash(
      `${loadHash(stateView)}&state&saved=${encodeURIComponent(JSON.stringify(seed))}`,
    );
    await new Promise((r) => setTimeout(r, 500));
    return {
      tab: await inView(() => document.getElementById("tab").textContent),
      errors: await errors(),
    };
  };
  const validSeed = await openSeeded({ tab: "chart" });
  const tooMany = { tab: "chart" };
  for (let i = 0; i < 40; i++) tooMany[`k${i}`] = i;
  const invalidSeed = await openSeeded(tooMany);
  expect(
    "stored state over the limits is not given to the view and is reported",
    validSeed.tab === "chart closed" &&
      validSeed.errors.length === 0 &&
      invalidSeed.tab === "none closed" &&
      invalidSeed.errors.some((e) => e.includes("not valid")),
    { validSeed, invalidSeed },
  );
}

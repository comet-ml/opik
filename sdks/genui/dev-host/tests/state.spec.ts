import { expect, loadHash, test, type Host } from "./support/helpers";
import { pagedView } from "./support/views";

type Saved = Record<string, unknown>;

const stateTable = {
  view: {
    ...pagedView.view,
    html: '<div id="table"></div><script>onViewData(function (d) { opikTable("#table", { rows: d.cost, pageSize: 5, pageSizeMenu: true }); })</script>',
  },
  data: pagedView.data,
};

const withHtml = (html: string) => ({
  ...stateTable,
  view: { ...stateTable.view, html },
});

const openView = (host: Host, example: unknown, saving: boolean) =>
  host.open(`${loadHash(example)}${saving ? "&state" : ""}`);

const stored = (host: Host) =>
  host.page.evaluate(
    () => (window as unknown as { savedViewState?: Saved }).savedViewState,
  );

const writes = (host: Host) =>
  host.page.evaluate(
    () => (window as unknown as { stateWrites?: number }).stateWrites ?? 0,
  );

const tableLook = async (host: Host) => {
  await expect
    .poll(
      () =>
        host.inView(() => document.querySelectorAll("#table tbody tr").length),
      { timeout: 10_000 },
    )
    .toBeGreaterThan(0);
  return host.inView(() => ({
    rows: document.querySelectorAll("#table tbody tr").length,
    sorted: document
      .querySelector("#table th[aria-sort]:not([aria-sort=none])")
      ?.getAttribute("aria-sort"),
    first: document.querySelector("#table tbody td:nth-child(3)")?.textContent,
  }));
};

const sortAndShowTen = async (host: Host) => {
  await host.inView(() =>
    [...document.querySelectorAll<HTMLButtonElement>("#table th button")]
      .find((b) => b.textContent === "usd")
      ?.click(),
  );
  await host.inView(() =>
    document
      .querySelector<HTMLButtonElement>('#table button[aria-haspopup="menu"]')
      ?.click(),
  );
  await host.inView(() =>
    [...document.querySelectorAll<HTMLElement>('#table [role="menuitemradio"]')]
      .find((item) => item.textContent === "10")
      ?.click(),
  );
  await expect
    .poll(() =>
      host.inView(() => document.querySelectorAll("#table tbody tr").length),
    )
    .toBe(10);
};

const sortedAndTen = { rows: 10, sorted: "descending", first: "3.19" };

test("a table's sort and rows per page come back when the view is rendered again", async ({
  host,
}) => {
  await openView(host, stateTable, true);
  await sortAndShowTen(host);
  await expect.poll(() => stored(host)).toBeTruthy();
  await host.renderAgain();
  await expect.poll(() => tableLook(host)).toEqual(sortedAndTen);
});

test("a table first drawn without rows still gets its saved sort and rows per page", async ({
  host,
}) => {
  await openView(host, stateTable, true);
  await sortAndShowTen(host);
  await expect.poll(() => stored(host)).toBeTruthy();
  await host.render(
    '<div id="table"></div><script>onViewData(function (d) { var options = { pageSize: 5, pageSizeMenu: true }; opikTable("#table", Object.assign({ rows: [] }, options)); opikTable("#table", Object.assign({ rows: d.cost }, options)); })</script>',
  );
  await host.waitInitialized();
  await expect.poll(() => tableLook(host)).toEqual(sortedAndTen);
});

test("a table whose state key is longer than the limit still remembers its sort and rows per page", async ({
  host,
}) => {
  await openView(
    host,
    withHtml(
      `<div id="table"></div><script>onViewData(function (d) { opikTable("#table", { rows: d.cost, pageSize: 5, pageSizeMenu: true, stateKey: "table:${"x".repeat(70)}" }); })</script>`,
    ),
    true,
  );
  await sortAndShowTen(host);
  await expect
    .poll(async () => Object.keys((await stored(host)) ?? {}))
    .toHaveLength(1);
  const [key] = Object.keys((await stored(host)) ?? {});
  expect(key.length).toBeLessThanOrEqual(64);
  await host.renderAgain();
  await expect
    .poll(async () => {
      const look = await tableLook(host);
      return { rows: look.rows, sorted: look.sorted };
    })
    .toEqual({ rows: 10, sorted: "descending" });
});

test("without a state adapter the view works and nothing is stored", async ({
  host,
}) => {
  await openView(host, stateTable, false);
  await sortAndShowTen(host);
  await host.page.waitForTimeout(1000);
  expect(await stored(host)).toBeUndefined();
  expect(await writes(host)).toBe(0);
  await host.renderAgain();
  const reloaded = await tableLook(host);
  expect(reloaded.rows).toBe(5);
  expect(reloaded.sorted).toBeUndefined();
});

test("a view cannot store invalid state or write faster than the rate limit", async ({
  host,
}) => {
  await openView(
    host,
    {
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
    },
    true,
  );
  await host.page.waitForTimeout(1000);
  expect(await stored(host)).toBeUndefined();
  await expect
    .poll(
      () => host.inView(() => document.getElementById("done")?.textContent),
      {
        timeout: 8000,
      },
    )
    .toBe("sent");
  await expect.poll(() => stored(host)).toEqual({ n: 99 });
  expect(await writes(host)).toBeLessThanOrEqual(2);
});

test("a state message from a nested frame is ignored", async ({ host }) => {
  await openView(
    host,
    {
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
    },
    true,
  );
  await expect
    .poll(() => host.inView(() => document.getElementById("done")?.textContent))
    .toBe("sent");
  await host.page.waitForTimeout(800);
  expect(await stored(host)).toBeUndefined();
  expect(await writes(host)).toBe(0);
});

const tabView = {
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

const tabText = (host: Host) =>
  host.inView(() => document.getElementById("tab")?.textContent);

test("a view remembers a value through opikViewState and local storage stays closed", async ({
  host,
}) => {
  await openView(host, tabView, true);
  await expect.poll(() => tabText(host)).toBe("none closed");
  await expect.poll(() => stored(host)).toEqual({ tab: "cost" });
  await host.renderAgain();
  await expect.poll(() => tabText(host)).toBe("cost closed");
});

test("stored state over the limits is not given to the view and is reported", async ({
  host,
}) => {
  const openSeeded = (seed: Saved) =>
    host.open(
      `${loadHash(tabView)}&state&saved=${encodeURIComponent(JSON.stringify(seed))}`,
    );
  await openSeeded({ tab: "chart" });
  await expect.poll(() => tabText(host)).toBe("chart closed");
  expect(await host.errors()).toEqual([]);

  const tooMany: Saved = { tab: "chart" };
  for (let i = 0; i < 40; i++) tooMany[`k${i}`] = i;
  await openSeeded(tooMany);
  await expect.poll(() => tabText(host)).toBe("none closed");
  await expect
    .poll(() => host.errors())
    .toContainEqual(expect.stringContaining("not valid"));
});

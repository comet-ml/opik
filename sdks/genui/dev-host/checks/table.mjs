import { tableView, pagedView } from "./fixtures.mjs";

export async function table(h) {
  const { page, open, loadHash, expect, viewFrame, inView, errors } = h;
  await open(loadHash(tableView));
  const tableDrawn = await viewFrame()
    .waitForFunction(
      () => document.querySelectorAll("#table tbody tr").length === 3,
      {
        timeout: 10000,
      },
    )
    .then(
      () => true,
      () => false,
    );
  expect(
    "a declared table library renders a table",
    tableDrawn,
    await errors(),
  );
  const markupAsText = await inView(() => ({
    images: document.querySelectorAll("#table img").length,
    text: document.querySelector("#table tbody td").textContent,
  }));
  expect(
    "the table writes a markup-looking value as text",
    markupAsText.images === 0 && markupAsText.text.startsWith("<img"),
    markupAsText,
  );
  await inView(() =>
    [...document.querySelectorAll("#table th button")]
      .find((b) => b.textContent === "usd")
      .click(),
  );
  const sortedUsd = await inView(() =>
    [...document.querySelectorAll("#table tbody tr")].map(
      (tr) => tr.children[1].textContent,
    ),
  );
  expect(
    "a table header sorts its column, numbers first descending",
    sortedUsd.join(",") === "12.4,7,3",
    sortedUsd,
  );
  const searched = {};
  for (const term of ["gpt", "12.4", "zzz", ""]) {
    searched[term || "(empty)"] = await viewFrame().evaluate(async (value) => {
      const input = document.querySelector(".ov-table-search input");
      input.value = value;
      input.dispatchEvent(new Event("input", { bubbles: true }));
      await new Promise((r) => setTimeout(r, 50));
      return [...document.querySelectorAll("#table tbody tr")]
        .map((tr) => tr.children[0].textContent)
        .filter((text) => !text.startsWith("No "));
    }, term);
  }
  expect(
    "the table search keeps rows where any column matches",
    JSON.stringify(searched.gpt) === '["gpt-4o"]' &&
      JSON.stringify(searched["12.4"]) === '["gpt-4o"]' &&
      searched.zzz.length === 0 &&
      searched["(empty)"].length === 3,
    searched,
  );

  await open(loadHash(pagedView));
  await viewFrame()
    .waitForFunction(
      () => document.querySelectorAll("#table tbody tr").length === 5,
      { timeout: 10000 },
    )
    .catch(() => {});
  const formatted = await inView(() =>
    [...document.querySelectorAll("#table tbody tr")]
      .slice(0, 4)
      .map((tr) => [tr.children[1].textContent, tr.children[2].textContent]),
  );
  expect(
    "duration and cost columns format as Opik does, cost rounded down to cents",
    JSON.stringify(formatted) ===
      JSON.stringify([
        ["1.3s", "<$0.01"],
        ["1.3s", "$0.29"],
        ["1.3s", "$0.58"],
        ["1.3s", "$0.87"],
      ]),
    formatted,
  );
  await inView(() =>
    [...document.querySelectorAll("#table th button")]
      .find((b) => b.textContent === "usd")
      .click(),
  );
  await inView(() =>
    document.querySelector('#table button[aria-haspopup="menu"]').focus(),
  );
  await page.keyboard.press("ArrowDown");
  const menuOpened = await inView(() => ({
    expanded: document
      .querySelector('#table button[aria-haspopup="menu"]')
      .getAttribute("aria-expanded"),
    focused: document.activeElement.textContent,
  }));
  await page.keyboard.press("ArrowDown");
  await page.keyboard.press("Enter");
  const resized = await inView(() => ({
    rows: document.querySelectorAll("#table tbody tr").length,
    first: document.querySelector("#table tbody td:nth-child(3)").textContent,
    menuHidden: document.querySelector(".ov-table-menu").hidden,
    focused: document.activeElement.getAttribute("aria-label"),
  }));
  expect(
    "an opted-in rows-per-page menu works from the keyboard and keeps the sort",
    menuOpened.expanded === "true" &&
      menuOpened.focused === "5" &&
      resized.rows === 10 &&
      resized.first === "$3.19" &&
      resized.menuHidden &&
      resized.focused === "Rows per page: 10",
    { menuOpened, resized },
  );

  const openTable = async (html, rows, hash = "") => {
    const example = {
      view: { ...tableView.view, html },
      data: { cost: rows },
    };
    await open(`${loadHash(example)}${hash}`);
    await viewFrame()
      .waitForFunction(
        () => document.querySelectorAll("#table tbody tr").length > 0,
        { timeout: 10000 },
      )
      .catch(() => {});
  };
  const plainTable =
    '<div id="table"></div><script>onViewData(function (d) { opikTable("#table", { rows: d.cost }); })</script>';
  const many = (n) =>
    Array.from({ length: n }, (_, i) => ({ id: `row-${i}`, n: i }));
  await openTable(plainTable, many(150));
  const defaultPaging = await inView(() => ({
    rows: document.querySelectorAll("#table tbody tr").length,
    footer: document.querySelector(".ov-table-footer").hidden
      ? null
      : document.querySelector(".ov-table-footer").textContent,
    buttons: [...document.querySelectorAll(".ov-table-footer button")].map(
      (b) => b.getAttribute("aria-label"),
    ),
    menu: document.querySelectorAll('[aria-haspopup="menu"]').length,
    search: document.querySelectorAll(".ov-table-search").length,
  }));
  await inView(() =>
    document
      .querySelector('.ov-table-footer button[aria-label="Next page"]')
      .click(),
  );
  defaultPaging.next = await inView(
    () => document.querySelector(".ov-table-footer span").textContent,
  );
  await openTable(plainTable, many(100));
  defaultPaging.onePage = await inView(
    () => document.querySelector(".ov-table-footer").hidden,
  );
  expect(
    "a table shows 100 rows a page and a one-line footer only when there are more",
    defaultPaging.rows === 100 &&
      defaultPaging.footer === "Showing 1-100 of 150" &&
      defaultPaging.buttons.join() === "Previous page,Next page" &&
      defaultPaging.menu === 0 &&
      defaultPaging.search === 0 &&
      defaultPaging.next === "Showing 101-150 of 150" &&
      defaultPaging.onePage === true,
    defaultPaging,
  );

  await openTable(
    '<div id="table"></div><script>onViewData(function (d) { window.rows = d.cost; opikTable("#table", { rows: d.cost }); })</script>',
    many(250),
  );
  await inView(() =>
    document
      .querySelector('.ov-table-footer button[aria-label="Next page"]')
      .click(),
  );
  await inView(() =>
    window.opikTable("#table", { rows: window.rows.slice(0, 120) }),
  );
  const keptPage = await inView(
    () => document.querySelector(".ov-table-footer span").textContent,
  );
  expect(
    "new rows keep the page, clamped to the last one",
    keptPage === "Showing 101-120 of 120",
    keptPage,
  );

  await openTable(plainTable, [
    {
      amount: "8412.5",
      rate: "0.0042",
      big: "12345678901234567890",
      code: "007",
      link: "see https://example.com/a?b=1, then",
    },
    {
      amount: 3,
      rate: "0.123456",
      big: "98765432109876543210",
      code: "012",
      link: "plain",
    },
  ]);
  const cells = await inView(() =>
    [...document.querySelectorAll("#table tbody tr")].map((tr) =>
      [...tr.children].map((td) => td.textContent),
    ),
  );
  const anchors = await inView(
    () => document.querySelectorAll("#table tbody a").length,
  );
  expect(
    "numbers are grouped with two decimals, small ones keep three significant digits, long ids and leading zeros stay text",
    cells[0][0] ===
      (8412.5).toLocaleString(undefined, { maximumFractionDigits: 2 }) &&
      cells[0][1] === "0.0042" &&
      cells[1][1] === "0.123" &&
      cells[0][2] === "12345678901234567890" &&
      cells[0][3] === "007" &&
      cells[1][3] === "012",
    cells,
  );
  expect(
    "a URL in a text cell stays plain text",
    anchors === 0 && cells[0][4] === "see https://example.com/a?b=1, then",
    { anchors, text: cells[0][4] },
  );

  await openTable(
    '<div id="table"></div><script>onViewData(function (d) { opikTable("#table", { rows: d.cost }); })</script>',
    [{ at: "2026-06-05 10:00:00.000000000" }, { at: "2026-06-04 23:30:00" }],
  );
  const times = await inView(() => {
    const date = new Intl.DateTimeFormat("en-GB", {
      day: "numeric",
      month: "short",
      year: "numeric",
    });
    const time = new Intl.DateTimeFormat("en-US", {
      hour: "numeric",
      minute: "2-digit",
    });
    const utc = (text) => {
      const d = new Date(text);
      return `${date.format(d)}, ${time.format(d)}`;
    };
    return {
      cells: [...document.querySelectorAll("#table tbody td")].map(
        (td) => td.textContent,
      ),
      expected: [utc("2026-06-05T10:00:00Z"), utc("2026-06-04T23:30:00Z")],
    };
  });
  expect(
    "a datetime without a zone, as ClickHouse returns it, is read as UTC",
    JSON.stringify(times.cells) === JSON.stringify(times.expected),
    times,
  );

  await openTable(
    '<div id="table"></div><script>onViewData(function (d) { opikTable("#table", { rows: d.cost, columns: [{ key: "usd", type: "cost" }, { key: "ms", type: "duration" }] }); })</script>',
    [
      { usd: 0, ms: 0 },
      { usd: null, ms: null },
      { usd: "", ms: "" },
      { usd: "n/a", ms: "n/a" },
      { usd: 0.004, ms: 1264.1 },
      { usd: 0.999, ms: 1 },
    ],
  );
  const zeros = await inView(() =>
    [...document.querySelectorAll("#table tbody tr")].map((tr) =>
      [...tr.children].map((td) => td.textContent),
    ),
  );
  expect(
    "a zero cost shows $0.00 and a missing or non-numeric value shows -",
    JSON.stringify(zeros) ===
      JSON.stringify([
        ["$0.00", "0s"],
        ["-", "-"],
        ["-", "-"],
        ["-", "-"],
        ["<$0.01", "1.3s"],
        ["$0.99", "0.001s"],
      ]),
    zeros,
  );
  const frameLook = await inView(() => {
    const scroll = getComputedStyle(document.querySelector(".ov-table-scroll"));
    const th = getComputedStyle(document.querySelector("#table th"));
    const root = getComputedStyle(document.documentElement);
    return {
      radius: scroll.borderTopLeftRadius,
      border: scroll.borderTopWidth + " " + scroll.borderTopStyle,
      borderColor: scroll.borderTopColor,
      expectedBorder: root.getPropertyValue("--ov-border-default").trim(),
      header: th.backgroundColor,
      expectedHeader: root.getPropertyValue("--ov-background-primary").trim(),
    };
  });
  const toRgb = (hex) => {
    const n = parseInt(hex.replace("#", ""), 16);
    return `rgb(${(n >> 16) & 255}, ${(n >> 8) & 255}, ${n & 255})`;
  };
  expect(
    "the table sits in a rounded bordered frame with a white header",
    frameLook.radius === "8px" &&
      frameLook.border === "1px solid" &&
      frameLook.borderColor === toRgb(frameLook.expectedBorder) &&
      frameLook.header === toRgb(frameLook.expectedHeader),
    frameLook,
  );

  const widths = () =>
    inView(() =>
      [...document.querySelectorAll("#table col")].map((col) =>
        parseInt(col.style.width, 10),
      ),
    );
  await openTable(
    '<div id="table"></div><script>onViewData(function (d) { opikTable("#table", { rows: d.cost }); })</script>',
    [
      { name: "a", note: "a fairly long piece of text that needs room" },
      { name: "b", note: "short" },
    ],
    "&state",
  );
  const fitted = await widths();
  const available = await inView(
    () => document.querySelector(".ov-table-scroll").clientWidth,
  );
  const drag = async (index, dx) => {
    const frame = await page.$("iframe.ov-frame");
    const frameBox = await frame.boundingBox();
    const handle = await viewFrame().evaluate((i) => {
      const box = document
        .querySelectorAll("#table .ov-table-resize")
        [i].getBoundingClientRect();
      return { x: box.x + box.width / 2, y: box.y + box.height / 2 };
    }, index);
    const x = frameBox.x + handle.x;
    const y = frameBox.y + handle.y;
    await page.mouse.move(x, y);
    await page.mouse.down();
    await page.mouse.move(x + dx / 2, y, { steps: 3 });
    await page.mouse.move(x + dx, y, { steps: 3 });
    await page.mouse.up();
  };
  await drag(1, -2000);
  const shrunk = await widths();
  await drag(1, 60);
  await new Promise((r) => setTimeout(r, 1000));
  const grown = await widths();
  const savedWidths = await page.evaluate(() => window.savedViewState);
  const sum = (list) => list.reduce((total, width) => total + width, 0);
  expect(
    "columns share the width so the table fills its container, and resize by drag down to 80 px, saved with the state",
    fitted[0] >= 80 &&
      fitted[1] > fitted[0] &&
      sum(fitted) === available &&
      shrunk[1] === 80 &&
      sum(shrunk) === available &&
      grown[1] === 140 &&
      sum(grown) === available &&
      Object.values(savedWidths ?? {})[0]?.widths?.note === 140,
    { available, fitted, shrunk, grown, savedWidths },
  );

  await openTable(
    plainTable,
    many(60).map((row) => ({
      ...row,
      ...Object.fromEntries(
        Array.from({ length: 14 }, (_, k) => [`col${k}`, "x".repeat(40)]),
      ),
    })),
  );
  const overflow = await inView(() => {
    const scroll = document.querySelector(".ov-table-scroll");
    scroll.scrollLeft = 200;
    return {
      wide: scroll.scrollWidth > scroll.clientWidth,
      scrolled: scroll.scrollLeft,
    };
  });
  expect(
    "a wide table overflows its frame and scrolls horizontally",
    overflow.wide && overflow.scrolled === 200,
    overflow,
  );

  const fillRows = many(60).map((row) => ({ ...row, label: `label ${row.n}` }));
  const fillAlone =
    "<style>html[data-ov-fill], html[data-ov-fill] body, html[data-ov-fill] #table { height: 100%; }</style>" +
    plainTable;
  const fillTitled =
    "<style>html[data-ov-fill], html[data-ov-fill] body { height: 100%; } html[data-ov-fill] body { display: flex; flex-direction: column; } html[data-ov-fill] #table { flex: 1; min-height: 0; }</style>" +
    "<h3>Slowest traces</h3>" +
    plainTable;
  const frameBox = () =>
    page.evaluate(() => {
      const frame = document.querySelector("iframe.ov-frame");
      return {
        fill: frame.hasAttribute("data-view-fill"),
        frame: Math.round(frame.getBoundingClientRect().height),
        cell: Math.round(
          document
            .querySelector('[data-testid="host-main"]')
            .getBoundingClientRect().height,
        ),
      };
    });
  const tableBox = () =>
    inView(() => {
      const scroll = document.querySelector(".ov-table-scroll");
      scroll.scrollTop = 400;
      const th = document.querySelector("#table th").getBoundingClientRect();
      return {
        marked: document.documentElement.hasAttribute("data-ov-fill"),
        scrolls: scroll.scrollHeight > scroll.clientHeight,
        headerTop: Math.round(
          th.top - scroll.getBoundingClientRect().top - scroll.clientTop,
        ),
        page: document.documentElement.scrollHeight <= innerHeight,
      };
    });
  const openFill = async (html, hash) => {
    await openTable(html, fillRows, hash);
    await new Promise((r) => setTimeout(r, 500));
    return { ...(await frameBox()), inside: await tableBox() };
  };
  const onlyTable = await openFill(fillAlone, "&fill");
  const withTitle = await openFill(fillTitled, "&fill");
  const noHeight = await openFill(plainTable, "&fill");
  const noOffer = await openFill(fillAlone, "");
  const scrollHeight = () =>
    inView(() => ({
      scroll: Math.round(
        document.querySelector(".ov-table-scroll").getBoundingClientRect()
          .height,
      ),
      table: Math.round(
        document.querySelector("#table table").getBoundingClientRect().height,
      ),
      documentScrolls: document.documentElement.scrollHeight > innerHeight,
    }));
  const tallHeader = fillTitled.replace(
    "<h3>Slowest traces</h3>",
    '<div style="height:280px;flex:none"></div>',
  );
  await openTable(tallHeader, fillRows, "&fill");
  await new Promise((r) => setTimeout(r, 500));
  const squeezed = await scrollHeight();
  await openTable(tallHeader, fillRows.slice(0, 2), "&fill");
  await new Promise((r) => setTimeout(r, 500));
  const short = await scrollHeight();
  const scrollsInside = (shot) =>
    shot.fill &&
    shot.frame === shot.cell &&
    shot.inside.scrolls &&
    shot.inside.headerTop === 0 &&
    shot.inside.page;
  expect(
    "a table whose element has the box's height scrolls inside it and keeps its header",
    scrollsInside(onlyTable),
    onlyTable,
  );
  expect(
    "next to a title the table takes the height that is left and scrolls inside",
    scrollsInside(withTitle),
    withTitle,
  );
  expect(
    "a table whose element has no height is as tall as its rows; without fill the frame takes the content height",
    noHeight.frame === 320 &&
      !noHeight.inside.scrolls &&
      !noHeight.inside.page &&
      !noOffer.fill &&
      noOffer.frame > 320 &&
      !noOffer.inside.marked &&
      !noOffer.inside.scrolls,
    { noHeight, noOffer },
  );
  expect(
    "a squeezed table keeps its header and three rows and the view scrolls; a short table is not stretched",
    squeezed.scroll === 130 &&
      squeezed.documentScrolls &&
      short.scroll === short.table + 2 &&
      short.scroll < 130,
    { squeezed, short },
  );
}

import { expect, loadHash, test, type Host } from "./support/helpers";
import {
  many,
  pagedView,
  plainTable,
  tableExample,
  tableView,
} from "./support/views";

const rowCount = (host: Host) =>
  host.inView(() => document.querySelectorAll("#table tbody tr").length);

const openTable = async (
  host: Host,
  html: string,
  rows: unknown[],
  hash = "",
) => {
  await host.open(`${loadHash(tableExample(html, rows))}${hash}`);
  await expect
    .poll(() => rowCount(host), { timeout: 10_000 })
    .toBeGreaterThan(0);
};

const cells = (host: Host) =>
  host.inView(() =>
    [...document.querySelectorAll("#table tbody tr")].map((tr) =>
      [...tr.children].map((td) => td.textContent ?? ""),
    ),
  );

const clickHeader = (host: Host, name: string) =>
  host.viewFrame().evaluate((label) => {
    [...document.querySelectorAll<HTMLButtonElement>("#table th button")]
      .find((b) => b.textContent === label)
      ?.click();
  }, name);

const clickNextPage = (host: Host) =>
  host.inView(() =>
    document
      .querySelector<HTMLButtonElement>(
        '.ov-table-footer button[aria-label="Next page"]',
      )
      ?.click(),
  );

const footerText = (host: Host) =>
  host.inView(
    () => document.querySelector(".ov-table-footer span")?.textContent,
  );

test.describe("the fixture table", () => {
  test.beforeEach(async ({ host }) => {
    await host.open(loadHash(tableView));
    await expect.poll(() => rowCount(host), { timeout: 10_000 }).toBe(3);
  });

  test("a declared table library renders a table", async ({ host }) => {
    expect(await host.errors()).toEqual([]);
  });

  test("the table writes a markup-looking value as text", async ({ host }) => {
    const shown = await host.inView(() => ({
      images: document.querySelectorAll("#table img").length,
      text: document.querySelector("#table tbody td")?.textContent,
    }));
    expect(shown.images).toBe(0);
    expect(shown.text).toMatch(/^<img/);
  });

  test("a table header sorts its column, numbers first descending", async ({
    host,
  }) => {
    await clickHeader(host, "usd");
    await expect
      .poll(async () => (await cells(host)).map((row) => row[1]))
      .toEqual(["12.4", "7", "3"]);
  });

  test("the table search keeps rows where any column matches", async ({
    host,
  }) => {
    const search = (term: string) =>
      host.viewFrame().evaluate(async (value) => {
        const input = document.querySelector<HTMLInputElement>(
          ".ov-table-search input",
        );
        if (!input) throw new Error("no search input");
        input.value = value;
        input.dispatchEvent(new Event("input", { bubbles: true }));
        await new Promise((r) => setTimeout(r, 50));
        return [...document.querySelectorAll("#table tbody tr")]
          .map((tr) => tr.children[0].textContent ?? "")
          .filter((text) => !text.startsWith("No "));
      }, term);
    expect(await search("gpt")).toEqual(["gpt-4o"]);
    expect(await search("12.4")).toEqual(["gpt-4o"]);
    expect(await search("zzz")).toEqual([]);
    expect(await search("")).toHaveLength(3);
  });
});

test.describe("the paged table", () => {
  test.beforeEach(async ({ host }) => {
    await host.open(loadHash(pagedView));
    await expect.poll(() => rowCount(host), { timeout: 10_000 }).toBe(5);
  });

  test("duration and cost columns format as Opik does, cost rounded down to cents", async ({
    host,
  }) => {
    expect(
      (await cells(host)).slice(0, 4).map((row) => [row[1], row[2]]),
    ).toEqual([
      ["1.3s", "<$0.01"],
      ["1.3s", "$0.29"],
      ["1.3s", "$0.58"],
      ["1.3s", "$0.87"],
    ]);
  });

  test("an opted-in rows-per-page menu works from the keyboard and keeps the sort", async ({
    host,
    page,
  }) => {
    await clickHeader(host, "usd");
    await host.inView(() =>
      document
        .querySelector<HTMLButtonElement>('#table button[aria-haspopup="menu"]')
        ?.focus(),
    );
    await page.keyboard.press("ArrowDown");
    expect(
      await host.inView(() => ({
        expanded: document
          .querySelector('#table button[aria-haspopup="menu"]')
          ?.getAttribute("aria-expanded"),
        focused: document.activeElement?.textContent,
      })),
    ).toEqual({ expanded: "true", focused: "5" });
    await page.keyboard.press("ArrowDown");
    await page.keyboard.press("Enter");
    await expect.poll(() => rowCount(host)).toBe(10);
    expect(
      await host.inView(() => ({
        first: document.querySelector("#table tbody td:nth-child(3)")
          ?.textContent,
        menuHidden:
          document.querySelector<HTMLElement>(".ov-table-menu")?.hidden,
        focused: document.activeElement?.getAttribute("aria-label"),
      })),
    ).toEqual({
      first: "$3.19",
      menuHidden: true,
      focused: "Rows per page: 10",
    });
  });
});

test("a table shows 100 rows a page and a one-line footer only when there are more", async ({
  host,
}) => {
  await openTable(host, plainTable, many(150));
  expect(
    await host.inView(() => {
      const footer = document.querySelector<HTMLElement>(".ov-table-footer");
      return {
        rows: document.querySelectorAll("#table tbody tr").length,
        footer: footer?.hidden ? null : footer?.textContent,
        buttons: [...document.querySelectorAll(".ov-table-footer button")].map(
          (b) => b.getAttribute("aria-label"),
        ),
        menu: document.querySelectorAll('[aria-haspopup="menu"]').length,
        search: document.querySelectorAll(".ov-table-search").length,
      };
    }),
  ).toEqual({
    rows: 100,
    footer: "Showing 1-100 of 150",
    buttons: ["Previous page", "Next page"],
    menu: 0,
    search: 0,
  });
  await clickNextPage(host);
  await expect.poll(() => footerText(host)).toBe("Showing 101-150 of 150");
  await openTable(host, plainTable, many(100));
  expect(
    await host.inView(
      () => document.querySelector<HTMLElement>(".ov-table-footer")?.hidden,
    ),
  ).toBe(true);
});

test("new rows keep the page, clamped to the last one", async ({ host }) => {
  await openTable(
    host,
    '<div id="table"></div><script>onViewData(function (d) { window.rows = d.cost; opikTable("#table", { rows: d.cost }); })</script>',
    many(250),
  );
  await clickNextPage(host);
  await host.inView(() => {
    const view = window as unknown as {
      rows: unknown[];
      opikTable: (target: string, options: { rows: unknown[] }) => void;
    };
    view.opikTable("#table", { rows: view.rows.slice(0, 120) });
  });
  await expect.poll(() => footerText(host)).toBe("Showing 101-120 of 120");
});

test.describe("cell text", () => {
  test.beforeEach(async ({ host }) => {
    await openTable(host, plainTable, [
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
  });

  test("numbers are grouped with two decimals, small ones keep three significant digits, long ids and leading zeros stay text", async ({
    host,
  }) => {
    const shown = await cells(host);
    expect(shown[0][0]).toBe(
      (8412.5).toLocaleString("en-US", { maximumFractionDigits: 2 }),
    );
    expect(shown[0][1]).toBe("0.0042");
    expect(shown[1][1]).toBe("0.123");
    expect(shown[0][2]).toBe("12345678901234567890");
    expect(shown[0][3]).toBe("007");
    expect(shown[1][3]).toBe("012");
  });

  test("a URL in a text cell stays plain text", async ({ host }) => {
    expect(
      await host.inView(
        () => document.querySelectorAll("#table tbody a").length,
      ),
    ).toBe(0);
    expect((await cells(host))[0][4]).toBe(
      "see https://example.com/a?b=1, then",
    );
  });
});

test("a datetime without a zone, as ClickHouse returns it, is read as UTC", async ({
  host,
}) => {
  await openTable(host, plainTable, [
    { at: "2026-06-05 10:00:00.000000000" },
    { at: "2026-06-04 23:30:00" },
  ]);
  const times = await host.inView(() => {
    const date = new Intl.DateTimeFormat("en-GB", {
      day: "numeric",
      month: "short",
      year: "numeric",
    });
    const time = new Intl.DateTimeFormat("en-US", {
      hour: "numeric",
      minute: "2-digit",
    });
    const utc = (text: string) => {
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
  expect(times.cells).toEqual(times.expected);
});

test.describe("cost and duration cells", () => {
  test.beforeEach(async ({ host }) => {
    await openTable(
      host,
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
  });

  test("a zero cost shows $0.00 and a missing or non-numeric value shows -", async ({
    host,
  }) => {
    expect(await cells(host)).toEqual([
      ["$0.00", "0s"],
      ["-", "-"],
      ["-", "-"],
      ["-", "-"],
      ["<$0.01", "1.3s"],
      ["$0.99", "0.001s"],
    ]);
  });

  test("the table sits in a rounded bordered frame with a white header", async ({
    host,
  }) => {
    const look = await host.inView(() => {
      const scroll = getComputedStyle(
        document.querySelector(".ov-table-scroll") as Element,
      );
      const th = getComputedStyle(
        document.querySelector("#table th") as Element,
      );
      const root = getComputedStyle(document.documentElement);
      return {
        radius: scroll.borderTopLeftRadius,
        border: `${scroll.borderTopWidth} ${scroll.borderTopStyle}`,
        borderColor: scroll.borderTopColor,
        expectedBorder: root.getPropertyValue("--ov-border-default").trim(),
        header: th.backgroundColor,
        expectedHeader: root.getPropertyValue("--ov-background-primary").trim(),
      };
    });
    const toRgb = (hex: string) => {
      const n = parseInt(hex.replace("#", ""), 16);
      return `rgb(${(n >> 16) & 255}, ${(n >> 8) & 255}, ${n & 255})`;
    };
    expect(look.radius).toBe("8px");
    expect(look.border).toBe("1px solid");
    expect(look.borderColor).toBe(toRgb(look.expectedBorder));
    expect(look.header).toBe(toRgb(look.expectedHeader));
  });
});

test("columns share the width so the table fills its container, and resize by drag down to 80 px, saved with the state", async ({
  host,
  page,
}) => {
  await openTable(
    host,
    plainTable,
    [
      { name: "a", note: "a fairly long piece of text that needs room" },
      { name: "b", note: "short" },
    ],
    "&state",
  );
  const widths = () =>
    host.inView(() =>
      [...document.querySelectorAll<HTMLElement>("#table col")].map((col) =>
        parseInt(col.style.width, 10),
      ),
    );
  const sum = (list: number[]) => list.reduce((total, w) => total + w, 0);
  const available = await host.inView(
    () => document.querySelector(".ov-table-scroll")?.clientWidth ?? 0,
  );
  const drag = async (index: number, dx: number) => {
    const frameBox = await page.locator("iframe.ov-frame").boundingBox();
    const handle = await host.viewFrame().evaluate((i) => {
      const box = document
        .querySelectorAll("#table .ov-table-resize")
        [i].getBoundingClientRect();
      return { x: box.x + box.width / 2, y: box.y + box.height / 2 };
    }, index);
    const x = (frameBox?.x ?? 0) + handle.x;
    const y = (frameBox?.y ?? 0) + handle.y;
    await page.mouse.move(x, y);
    await page.mouse.down();
    await page.mouse.move(x + dx / 2, y, { steps: 3 });
    await page.mouse.move(x + dx, y, { steps: 3 });
    await page.mouse.up();
  };

  await expect
    .poll(async () => {
      const first = JSON.stringify(await widths());
      await page.waitForTimeout(150);
      const second = await widths();
      return first === JSON.stringify(second) && sum(second) === available;
    })
    .toBe(true);
  const fitted = await widths();
  expect(fitted[0]).toBeGreaterThanOrEqual(80);
  expect(fitted[1]).toBeGreaterThan(fitted[0]);

  await drag(1, -800);
  await expect.poll(async () => (await widths())[1]).toBe(80);
  expect(sum(await widths())).toBe(available);

  await drag(1, 60);
  await expect.poll(async () => (await widths())[1]).toBe(140);
  expect(sum(await widths())).toBe(available);
  await expect
    .poll(() =>
      page.evaluate(() => {
        const saved = (
          window as unknown as {
            savedViewState?: Record<
              string,
              { widths?: Record<string, number> }
            >;
          }
        ).savedViewState;
        return Object.values(saved ?? {})[0]?.widths?.note;
      }),
    )
    .toBe(140);
});

test("a wide table overflows its frame and scrolls horizontally", async ({
  host,
}) => {
  await openTable(
    host,
    plainTable,
    many(60).map((row) => ({
      ...row,
      ...Object.fromEntries(
        Array.from({ length: 14 }, (_, k) => [`col${k}`, "x".repeat(40)]),
      ),
    })),
  );
  expect(
    await host.inView(() => {
      const scroll = document.querySelector(".ov-table-scroll") as HTMLElement;
      scroll.scrollLeft = 200;
      return {
        wide: scroll.scrollWidth > scroll.clientWidth,
        scrolled: scroll.scrollLeft,
      };
    }),
  ).toEqual({ wide: true, scrolled: 200 });
});

test.describe("a table in a box of fixed height", () => {
  const fillRows = many(60).map((row) => ({ ...row, label: `label ${row.n}` }));
  const fillAlone =
    "<style>html[data-ov-fill], html[data-ov-fill] body, html[data-ov-fill] #table { height: 100%; }</style>" +
    plainTable;
  const fillTitled =
    "<style>html[data-ov-fill], html[data-ov-fill] body { height: 100%; } html[data-ov-fill] body { display: flex; flex-direction: column; } html[data-ov-fill] #table { flex: 1; min-height: 0; }</style>" +
    "<h3>Slowest traces</h3>" +
    plainTable;
  const tallHeader = fillTitled.replace(
    "<h3>Slowest traces</h3>",
    '<div style="height:280px;flex:none"></div>',
  );

  const frameBox = (host: Host) =>
    host.page.evaluate(() => {
      const frame = document.querySelector("iframe.ov-frame") as HTMLElement;
      return {
        fill: frame.hasAttribute("data-view-fill"),
        frame: Math.round(frame.getBoundingClientRect().height),
        cell: Math.round(
          (
            document.querySelector('[data-testid="host-main"]') as HTMLElement
          ).getBoundingClientRect().height,
        ),
      };
    });
  const tableBox = (host: Host) =>
    host.inView(() => {
      const scroll = document.querySelector(".ov-table-scroll") as HTMLElement;
      scroll.scrollTop = 400;
      const th = (
        document.querySelector("#table th") as HTMLElement
      ).getBoundingClientRect();
      return {
        marked: document.documentElement.hasAttribute("data-ov-fill"),
        scrolls: scroll.scrollHeight > scroll.clientHeight,
        headerTop: Math.round(
          th.top - scroll.getBoundingClientRect().top - scroll.clientTop,
        ),
        page: document.documentElement.scrollHeight <= innerHeight,
      };
    });
  const scrollsInside = async (host: Host) => {
    await expect
      .poll(async () => (await frameBox(host)).frame)
      .toBe((await frameBox(host)).cell);
    expect((await frameBox(host)).fill).toBe(true);
    await expect
      .poll(() => tableBox(host))
      .toMatchObject({
        scrolls: true,
        headerTop: 0,
        page: true,
      });
  };
  const scrollHeight = (host: Host) =>
    host.inView(() => ({
      scroll: Math.round(
        (
          document.querySelector(".ov-table-scroll") as HTMLElement
        ).getBoundingClientRect().height,
      ),
      table: Math.round(
        (
          document.querySelector("#table table") as HTMLElement
        ).getBoundingClientRect().height,
      ),
      documentScrolls: document.documentElement.scrollHeight > innerHeight,
    }));

  test("a table whose element has the box's height scrolls inside it and keeps its header", async ({
    host,
  }) => {
    await openTable(host, fillAlone, fillRows, "&fill");
    await scrollsInside(host);
  });

  test("next to a title the table takes the height that is left and scrolls inside", async ({
    host,
  }) => {
    await openTable(host, fillTitled, fillRows, "&fill");
    await scrollsInside(host);
  });

  test("a table whose element has no height is as tall as its rows; without fill the frame takes the content height", async ({
    host,
  }) => {
    await openTable(host, plainTable, fillRows, "&fill");
    await expect.poll(async () => (await frameBox(host)).frame).toBe(320);
    expect(await tableBox(host)).toMatchObject({ scrolls: false, page: false });

    await openTable(host, fillAlone, fillRows);
    await expect
      .poll(async () => (await frameBox(host)).frame)
      .toBeGreaterThan(320);
    expect((await frameBox(host)).fill).toBe(false);
    expect(await tableBox(host)).toMatchObject({
      marked: false,
      scrolls: false,
    });
  });

  test("a squeezed table keeps its header and three rows and the view scrolls; a short table is not stretched", async ({
    host,
  }) => {
    await openTable(host, tallHeader, fillRows, "&fill");
    await expect.poll(async () => (await scrollHeight(host)).scroll).toBe(130);
    expect((await scrollHeight(host)).documentScrolls).toBe(true);

    await openTable(host, tallHeader, fillRows.slice(0, 2), "&fill");
    await expect
      .poll(async () => {
        const short = await scrollHeight(host);
        return short.scroll === short.table + 2;
      })
      .toBe(true);
    expect((await scrollHeight(host)).scroll).toBeLessThan(130);
  });
});

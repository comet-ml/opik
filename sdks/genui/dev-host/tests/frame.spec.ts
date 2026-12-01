import { expect, test, type Host } from "./support/helpers";

const dataView =
  '<p id="v">pending</p><script>onViewData(function (d) { document.getElementById("v").textContent = "got " + d.cost[0].model; })</script>';

const setFrame = (host: Host, html: string, engineVersion: number) =>
  host.page.evaluate(
    (props) =>
      (
        window as unknown as {
          setFrame: (p: { html: string; engineVersion: number }) => void;
        }
      ).setFrame(props),
    { html, engineVersion },
  );

const shownText = async (host: Host) => {
  await expect(host.page.locator("iframe.ov-frame")).toHaveCount(1);
  await expect
    .poll(() =>
      host.inView(() => document.getElementById("v")?.textContent ?? ""),
    )
    .toBe("got gpt-4o");
};

test.beforeEach(async ({ host }) => {
  await host.open("frame");
});

test("an html change re-renders the same frame", async ({ host, page }) => {
  await page
    .locator("iframe.ov-frame")
    .evaluate((frame) => frame.setAttribute("data-mark", "first"));
  await setFrame(host, dataView, 1);
  await shownText(host);
  await expect(page.locator("iframe.ov-frame")).toHaveAttribute(
    "data-mark",
    "first",
  );
  expect(await host.errors()).toEqual([]);
});

test("the same html renders again after an unsupported version", async ({
  host,
  page,
}) => {
  await setFrame(host, dataView, 1);
  await shownText(host);
  await setFrame(host, dataView, 99);
  await expect(page.locator(".ov-view .ov-error")).toBeVisible();
  await setFrame(host, dataView, 1);
  await shownText(host);
  expect(await host.errors()).toEqual([]);
});

test("a stopped frame recovers with new html", async ({ host }) => {
  await setFrame(
    host,
    '<script>onViewData(function () { location.href = "about:blank"; })</script>',
    1,
  );
  await host.stopped();
  await setFrame(host, dataView, 1);
  await shownText(host);
});

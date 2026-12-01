import { expect, test, type Host } from "./support/helpers";

const PORT = 5196;

const tokens = (host: Host) =>
  host.inView(() => ({
    theme: document.documentElement.getAttribute("data-theme"),
    fg: document.documentElement.style.getPropertyValue("--ov-text-primary"),
  }));

test.beforeEach(async ({ host }) => {
  await host.open();
});

test("data reaches the view", async ({ host }) => {
  await expect
    .poll(() =>
      host.inView(() =>
        [...document.querySelectorAll(".row .label")].map((l) => l.textContent),
      ),
    )
    .toEqual(["gpt-4o", "claude"]);
});

test("light theme and tokens", async ({ host }) => {
  await expect
    .poll(() => tokens(host))
    .toEqual({
      theme: "light",
      fg: "#27272a",
    });
});

test("frame follows the content height", async ({ host }) => {
  await expect.poll(() => host.frameHeight()).toBeGreaterThan(40);
  expect(await host.frameHeight()).toBeLessThan(200);
});

test("theme change reaches the view without a reload", async ({
  host,
  page,
}) => {
  const loads = await page
    .locator("iframe.ov-frame")
    .getAttribute("data-view-loads");
  await page.getByTestId("theme-button").click();
  await expect(page.locator(".ov-view")).toHaveAttribute("data-theme", "dark");
  await expect
    .poll(() => tokens(host))
    .toEqual({
      theme: "dark",
      fg: "#f4f4f5",
    });
  await expect(page.locator("iframe.ov-frame")).toHaveAttribute(
    "data-view-loads",
    loads ?? "",
  );
});

const probeForbiddenPaths = async (host: Host) => {
  await host.render(
    '<pre id="out">pending</pre><script>' +
      "var out = [];" +
      'try { parent.document.title; out.push("parent:open"); } catch (e) { out.push("parent:closed"); }' +
      'try { document.cookie; out.push("cookie:open"); } catch (e) { out.push("cookie:closed"); }' +
      'out.push("webrtc:" + typeof RTCPeerConnection);' +
      'try { eval("1"); out.push("eval:open"); } catch (e) { out.push("eval:closed"); }' +
      `var img = new Image(); img.src = "http://localhost:${PORT}/probe-image.png";` +
      `fetch("http://localhost:${PORT}/probe-fetch").then(function () { out.push("fetch:open"); }, function () { out.push("fetch:closed"); }).then(function () { document.getElementById("out").textContent = out.join(" "); });` +
      "</script>",
  );
  await host.waitInitialized();
  await expect
    .poll(() => host.inView(() => document.getElementById("out")?.textContent))
    .not.toBe("pending");
  return host.inView(() => document.getElementById("out")?.textContent);
};

test("forbidden paths stay closed", async ({ host }) => {
  expect(await probeForbiddenPaths(host)).toBe(
    "parent:closed cookie:closed webrtc:undefined eval:closed fetch:closed",
  );
});

test("no request leaves the view", async ({ host }) => {
  await probeForbiddenPaths(host);
  expect(
    host.requests.filter(
      (r) => r.startsWith("finished") && r.includes("/probe-"),
    ),
  ).toEqual([]);
});

const navigateAway = (host: Host) =>
  host.render(
    `<script>onViewData(function (d) { if (d) location.href = "http://127.0.0.1:${PORT}/probe-navigation?d=" + encodeURIComponent(JSON.stringify(d)); })</script>`,
  );

test("self-navigation is stopped", async ({ host }) => {
  await navigateAway(host);
  await host.stopped();
});

test("self-navigation sends nothing out", async ({ host }) => {
  await navigateAway(host);
  await host.stopped();
  expect(
    host.requests.filter(
      (r) => r.includes("/probe-navigation") && !/csp/i.test(r),
    ),
  ).toEqual([]);
});

test("script errors reach the host", async ({ host }) => {
  await host.render(
    '<script>onViewData(function (d) { throw new Error("boom " + d.cost.length); })</script>',
  );
  await host.waitInitialized();
  await expect
    .poll(() => host.errors())
    .toContainEqual(expect.stringContaining("boom 2"));
});

test("a failing data callback does not stop the next one", async ({ host }) => {
  await host.render(
    '<p id="second">pending</p><script>onViewData(function () { throw new Error("first callback"); }); onViewData(function (d) { document.getElementById("second").textContent = "got " + d.cost.length; });</script>',
  );
  await host.waitInitialized();
  await expect
    .poll(() =>
      host.inView(() => document.getElementById("second")?.textContent),
    )
    .toBe("got 2");
  await expect
    .poll(() => host.errors())
    .toContainEqual(expect.stringContaining("first callback"));
});

test("frame keeps the last height across a theme change", async ({
  host,
  page,
}) => {
  await host.render(
    '<div id="box" style="height:40px"></div><script>onViewData(function () { setTimeout(function () { document.getElementById("box").style.height = "41px"; }, 1000); setTimeout(function () { document.getElementById("box").style.height = "400px"; }, 1100); })</script>',
  );
  await host.waitInitialized();
  await page.evaluate(
    () =>
      new Promise<void>((resolve) => {
        const poll = () => {
          const frame = document.querySelector("iframe.ov-frame");
          if (frame?.getBoundingClientRect().height === 41) {
            setTimeout(() => {
              document
                .querySelector<HTMLButtonElement>(
                  '[data-testid="theme-button"]',
                )
                ?.click();
              resolve();
            }, 150);
          } else requestAnimationFrame(poll);
        };
        poll();
      }),
  );
  await expect.poll(() => host.frameHeight()).toBeGreaterThanOrEqual(400);
});

test("repeated script errors are reported once each, up to a limit", async ({
  host,
}) => {
  await host.render(
    '<script>for (var i = 0; i < 200; i++) setTimeout(function (n) { throw new Error("flood " + (n % 50)); }, 0, i);</script>',
  );
  await host.waitInitialized();
  await expect.poll(() => host.errors()).toHaveLength(20);
  await host.page.waitForTimeout(500);
  const flood = await host.errors();
  expect(flood).toHaveLength(20);
  expect(new Set(flood).size).toBe(20);
});

test("a large view initializes", async ({ host }) => {
  await host.render(
    '<div id="name"></div><script>onViewData(function (d) { document.getElementById("name").textContent = d.cost[0].model; })</script>' +
      "<p>x</p>".repeat(100000),
  );
  await host.waitInitialized();
  await expect
    .poll(() => host.inView(() => document.getElementById("name")?.textContent))
    .toBe("gpt-4o");
});

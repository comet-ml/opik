import path from "node:path";

export async function sandbox(h) {
  const {
    page,
    port,
    shots,
    requests,
    expect,
    viewFrame,
    initializedCount,
    waitInitialized,
    inView,
    errors,
    render,
    settle,
  } = h;
  await page.goto(`http://localhost:${port}/`, { waitUntil: "networkidle0" });
  await waitInitialized();
  await settle();
  const rows = await inView(() =>
    [...document.querySelectorAll(".row .label")].map((l) => l.textContent),
  );
  expect("data reaches the view", rows.join() === "gpt-4o,claude", rows);
  const light = await inView(() => ({
    theme: document.documentElement.getAttribute("data-theme"),
    fg: document.documentElement.style.getPropertyValue("--ov-text-primary"),
  }));
  expect(
    "light theme and tokens",
    light.theme === "light" && light.fg === "#27272a",
    light,
  );
  const height = await page.evaluate(
    () =>
      document.querySelector("iframe.ov-frame").getBoundingClientRect().height,
  );
  expect(
    "frame follows the content height",
    height > 40 && height < 200,
    height,
  );
  await page.screenshot({
    path: path.join(shots, "light.png"),
    fullPage: true,
  });

  await page.click('[data-testid="theme-button"]');
  await page.waitForFunction(
    () =>
      document.querySelector(".ov-view")?.getAttribute("data-theme") === "dark",
  );
  await settle();
  const dark = await inView(() => ({
    theme: document.documentElement.getAttribute("data-theme"),
    fg: document.documentElement.style.getPropertyValue("--ov-text-primary"),
  }));
  expect(
    "theme change reaches the view without a reload",
    dark.theme === "dark" && dark.fg === "#f4f4f5",
    dark,
  );
  await page.screenshot({ path: path.join(shots, "dark.png"), fullPage: true });

  await render(
    '<pre id="out">pending</pre><script>' +
      "var out = [];" +
      'try { parent.document.title; out.push("parent:open"); } catch (e) { out.push("parent:closed"); }' +
      'try { document.cookie; out.push("cookie:open"); } catch (e) { out.push("cookie:closed"); }' +
      'out.push("webrtc:" + typeof RTCPeerConnection);' +
      'try { eval("1"); out.push("eval:open"); } catch (e) { out.push("eval:closed"); }' +
      'var img = new Image(); img.src = "http://localhost:' +
      port +
      '/probe-image.png";' +
      'fetch("http://localhost:' +
      port +
      '/probe-fetch").then(function () { out.push("fetch:open"); }, function () { out.push("fetch:closed"); }).then(function () { document.getElementById("out").textContent = out.join(" "); });' +
      "</script>",
  );
  await waitInitialized();
  await viewFrame().waitForFunction(
    () => document.getElementById("out")?.textContent !== "pending",
    { timeout: 10000 },
  );
  const probes = await inView(() => document.getElementById("out").textContent);
  expect(
    "forbidden paths stay closed",
    probes ===
      "parent:closed cookie:closed webrtc:undefined eval:closed fetch:closed",
    probes,
  );
  expect(
    "no request leaves the view",
    !requests.some((r) => r.startsWith("finished") && r.includes("/probe-")),
    requests.filter((r) => r.includes("/probe-")),
  );

  await render(
    '<script>onViewData(function (d) { if (d) location.href = "http://127.0.0.1:' +
      port +
      '/probe-navigation?d=" + encodeURIComponent(JSON.stringify(d)); })</script>',
  );
  const navigation = await page
    .waitForFunction(
      () =>
        document.querySelector(".ov-view .ov-error")?.textContent ===
        "The view tried to leave its sandbox and was stopped.",
      { timeout: 10000 },
    )
    .then(() => "stopped")
    .catch(() => "not stopped");
  expect("self-navigation is stopped", navigation === "stopped", navigation);
  expect(
    "self-navigation sends nothing out",
    !requests.some((r) => r.includes("/probe-navigation") && !/csp/i.test(r)),
    requests.filter((r) => r.includes("/probe-navigation")),
  );

  await render(
    '<script>onViewData(function (d) { throw new Error("boom " + d.cost.length); })</script>',
  );
  await waitInitialized();
  await page
    .waitForFunction(
      () =>
        [...document.querySelectorAll('[data-testid="errors"] li')].length > 0,
      { timeout: 5000 },
    )
    .catch(() => {});
  const scriptErrors = await errors();
  expect(
    "script errors reach the host",
    scriptErrors.some((e) => e.includes("boom 2")),
    scriptErrors,
  );

  await render(
    '<p id="second">pending</p><script>onViewData(function () { throw new Error("first callback"); }); onViewData(function (d) { document.getElementById("second").textContent = "got " + d.cost.length; });</script>',
  );
  await waitInitialized();
  await viewFrame()
    .waitForFunction(
      () => document.getElementById("second")?.textContent !== "pending",
      { timeout: 5000 },
    )
    .catch(() => {});
  const second = await inView(
    () => document.getElementById("second").textContent,
  );
  const callbackErrors = await errors();
  expect(
    "a failing data callback does not stop the next one",
    second === "got 2" &&
      callbackErrors.some((e) => e.includes("first callback")),
    { second, callbackErrors },
  );

  await render(
    '<div id="box" style="height:40px"></div><script>onViewData(function () { setTimeout(function () { document.getElementById("box").style.height = "41px"; }, 1000); setTimeout(function () { document.getElementById("box").style.height = "400px"; }, 1100); })</script>',
  );
  await waitInitialized();
  await page.evaluate(
    () =>
      new Promise((resolve) => {
        const poll = () => {
          const frame = document.querySelector("iframe.ov-frame");
          if (frame?.getBoundingClientRect().height === 41) {
            setTimeout(() => {
              document.querySelector('[data-testid="theme-button"]').click();
              resolve();
            }, 150);
          } else requestAnimationFrame(poll);
        };
        poll();
      }),
  );
  await settle();
  const settledHeight = await page.evaluate(
    () =>
      document.querySelector("iframe.ov-frame").getBoundingClientRect().height,
  );
  expect(
    "frame keeps the last height across a theme change",
    settledHeight >= 400,
    settledHeight,
  );

  await render(
    '<script>for (var i = 0; i < 200; i++) setTimeout(function (n) { throw new Error("flood " + (n % 50)); }, 0, i);</script>',
  );
  await waitInitialized();
  await new Promise((r) => setTimeout(r, 1000));
  const flood = await errors();
  expect(
    "repeated script errors are reported once each, up to a limit",
    flood.length === 20 && new Set(flood).size === 20,
    flood.length,
  );

  await render(
    '<div id="name"></div><script>onViewData(function (d) { document.getElementById("name").textContent = d.cost[0].model; })</script>' +
      "<p>x</p>".repeat(100000),
  );
  await page.waitForFunction(
    () =>
      Number(
        document
          .querySelector("iframe.ov-frame")
          ?.getAttribute("data-view-loads"),
      ) > 0,
    { timeout: 20000 },
  );
  await waitInitialized();
  await settle();
  const large = {
    initialized: await initializedCount(),
    name: await inView(() => document.getElementById("name")?.textContent),
  };
  expect(
    "a large view initializes",
    large.initialized > 0 && large.name === "gpt-4o",
    large,
  );
}

export async function frame(h) {
  const { page, port, expect, viewFrame, waitInitialized, inView, errors } = h;
  await page.goto(`http://localhost:${port}/#frame`, {
    waitUntil: "networkidle0",
  });
  await page.reload({ waitUntil: "networkidle0" });
  await waitInitialized();
  const setFrame = (props) => page.evaluate((p) => window.setFrame(p), props);
  const frameText = async (id) => {
    await page.waitForSelector("iframe.ov-frame", { timeout: 5000 });
    await new Promise((r) => setTimeout(r, 300));
    if (!viewFrame()) return "no frame";
    return viewFrame()
      .waitForFunction(
        (el) => document.getElementById(el)?.textContent?.startsWith("got"),
        { timeout: 5000 },
        id,
      )
      .then(() => inView(() => document.querySelector("p").textContent))
      .catch(() => "not rendered");
  };
  const stoppedShown = () =>
    page
      .waitForFunction(
        () =>
          document.querySelector(".ov-view .ov-error")?.textContent ===
          "The view tried to leave its sandbox and was stopped.",
        { timeout: 5000 },
      )
      .then(
        () => true,
        () => false,
      );
  const dataView =
    '<p id="v">pending</p><script>onViewData(function (d) { document.getElementById("v").textContent = "got " + d.cost[0].model; })</script>';

  await page.evaluate(() => {
    document.querySelector("iframe.ov-frame").dataset.mark = "first";
  });
  await setFrame({ html: dataView, engineVersion: 1 });
  const inPlace = {
    text: await frameText("v"),
    sameElement: await page.evaluate(
      () => document.querySelector("iframe.ov-frame")?.dataset.mark,
    ),
    errors: await errors(),
  };
  expect(
    "an html change re-renders the same frame",
    inPlace.text === "got gpt-4o" &&
      inPlace.sameElement === "first" &&
      inPlace.errors.length === 0,
    inPlace,
  );

  await setFrame({ html: dataView, engineVersion: 99 });
  await page.waitForSelector(".ov-view .ov-error");
  await setFrame({ html: dataView, engineVersion: 1 });
  const remount = { text: await frameText("v"), errors: await errors() };
  expect(
    "the same html renders again after an unsupported version",
    remount.text === "got gpt-4o" && remount.errors.length === 0,
    remount,
  );

  await setFrame({
    html: '<script>onViewData(function () { location.href = "about:blank"; })</script>',
    engineVersion: 1,
  });
  const stoppedFirst = await stoppedShown();
  await setFrame({ html: dataView, engineVersion: 1 });
  const recovered = await frameText("v");
  expect(
    "a stopped frame recovers with new html",
    stoppedFirst && recovered === "got gpt-4o",
    { stoppedFirst, recovered },
  );
}

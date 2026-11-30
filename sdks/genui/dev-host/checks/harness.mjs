export function createHarness({ page, port, shots }) {
  const results = {};
  const failures = [];
  const logs = [];
  const requests = [];
  page.on("console", (m) => logs.push(`${m.type()}: ${m.text()}`));
  page.on("pageerror", (e) => logs.push(`pageerror: ${e.message}`));
  page.on("requestfinished", (r) => requests.push(`finished ${r.url()}`));
  page.on("requestfailed", (r) =>
    requests.push(`failed ${r.url()} ${r.failure()?.errorText}`),
  );
  const expect = (name, ok, actual) => {
    results[name] = actual;
    if (!ok) failures.push(name);
  };
  const viewFrame = () =>
    page.frames().find((f) => f.parentFrame() === page.mainFrame());
  const initializedCount = () =>
    page.evaluate(() =>
      Number(
        document
          .querySelector("iframe.ov-frame")
          ?.getAttribute("data-view-initialized") ?? 0,
      ),
    );
  const waitInitialized = () =>
    page.waitForFunction(
      () =>
        Number(
          document
            .querySelector("iframe.ov-frame")
            ?.getAttribute("data-view-initialized"),
        ) > 0,
      { timeout: 10000 },
    );
  const loadHash = (example) =>
    `load=${encodeURIComponent(JSON.stringify(example))}`;
  const open = async (hash, { initialized = true } = {}) => {
    await page.goto(`http://localhost:${port}/#${hash}`, {
      waitUntil: "networkidle0",
    });
    await page.reload({ waitUntil: "networkidle0" });
    if (initialized) await waitInitialized();
  };
  const inView = (fn) => viewFrame().evaluate(fn);
  const errors = () =>
    page.evaluate(() =>
      [...document.querySelectorAll('[data-testid="errors"] li')].map(
        (li) => li.textContent,
      ),
    );
  const render = async (html) => {
    await page.evaluate((text) => {
      const el = document.querySelector('[data-testid="html-input"]');
      const setter = Object.getOwnPropertyDescriptor(
        HTMLTextAreaElement.prototype,
        "value",
      ).set;
      setter.call(el, text);
      el.dispatchEvent(new Event("input", { bubbles: true }));
    }, html);
    await page.click('[data-testid="render-button"]');
    await new Promise((r) => setTimeout(r, 300));
  };
  const settle = () => new Promise((r) => setTimeout(r, 500));
  return {
    page,
    port,
    shots,
    results,
    failures,
    logs,
    requests,
    expect,
    viewFrame,
    initializedCount,
    waitInitialized,
    loadHash,
    open,
    inView,
    errors,
    render,
    settle,
  };
}

import { test as base, expect, type Frame, type Page } from "@playwright/test";

const EXPECTED_ERRORS =
  /favicon|probe-|Content Security Policy|TrustedHTML|TrustedScript|EvalError|unsafe-eval|boom|flood|first callback|late callback|Failed to load resource|Failed to fetch/;

export const loadHash = (example: unknown) =>
  `load=${encodeURIComponent(JSON.stringify(example))}`;

const frameAttribute = (page: Page, name: string) =>
  page.evaluate(
    (attribute) =>
      Number(
        document.querySelector("iframe.ov-frame")?.getAttribute(attribute) ?? 0,
      ),
    name,
  );

export class Host {
  readonly requests: string[] = [];
  readonly consoleErrors: string[] = [];

  constructor(readonly page: Page) {
    page.on("console", (message) => {
      if (message.type() === "error") this.consoleErrors.push(message.text());
    });
    page.on("pageerror", (error) => this.consoleErrors.push(error.message));
    page.on("requestfinished", (request) =>
      this.requests.push(`finished ${request.url()}`),
    );
    page.on("requestfailed", (request) =>
      this.requests.push(
        `failed ${request.url()} ${request.failure()?.errorText}`,
      ),
    );
  }

  async open(hash = "", { initialized = true } = {}) {
    const loaded = this.page.url() !== "about:blank";
    await this.page.goto(`/#${hash}`);
    if (loaded) await this.page.reload();
    if (initialized) await this.waitInitialized();
  }

  initializedCount() {
    return frameAttribute(this.page, "data-view-initialized");
  }

  async waitInitialized() {
    await expect
      .poll(() => this.initializedCount(), { timeout: 10_000 })
      .toBeGreaterThan(0);
  }

  viewFrame(): Frame {
    const frame = this.page
      .frames()
      .find((f) => f.parentFrame() === this.page.mainFrame());
    if (!frame) throw new Error("the view frame is not mounted");
    return frame;
  }

  inView<R>(fn: () => R | Promise<R>): Promise<R> {
    return this.viewFrame().evaluate(fn);
  }

  errors() {
    return this.page.locator('[data-testid="errors"] li').allTextContents();
  }

  async render(html: string) {
    await this.page.evaluate(() =>
      document.querySelector("iframe.ov-frame")?.setAttribute("data-old", ""),
    );
    await this.page.evaluate((text) => {
      const el = document.querySelector<HTMLTextAreaElement>(
        '[data-testid="html-input"]',
      );
      if (!el) throw new Error("no html input");
      const setter = Object.getOwnPropertyDescriptor(
        HTMLTextAreaElement.prototype,
        "value",
      )?.set;
      setter?.call(el, text);
      el.dispatchEvent(new Event("input", { bubbles: true }));
    }, html);
    await this.page.getByTestId("render-button").click();
    await expect(this.page.locator("iframe.ov-frame[data-old]")).toHaveCount(
      0,
      { timeout: 20_000 },
    );
  }

  async renderAgain() {
    const html = await this.page.getByTestId("html-input").inputValue();
    await this.render(`${html} `);
    await this.waitInitialized();
  }

  frameHeight() {
    return this.page
      .locator("iframe.ov-frame")
      .evaluate((frame) => frame.getBoundingClientRect().height);
  }

  stopped() {
    return expect(this.page.locator(".ov-view .ov-error")).toHaveText(
      "The view tried to leave its sandbox and was stopped.",
    );
  }

  unexpectedErrors() {
    return this.consoleErrors.filter((text) => !EXPECTED_ERRORS.test(text));
  }
}

export const test = base.extend<{ host: Host }>({
  host: async ({ page }, provide) => {
    const host = new Host(page);
    await provide(host);
    expect(host.unexpectedErrors(), "unexpected console errors").toEqual([]);
  },
});

export { expect };

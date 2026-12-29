import { logger, Opik } from "opik";
import { OpikExporter } from "../src/exporter";
import { mockAPIFunction } from "./mockUtils";

const span = (scope: string) => ({
  name: "span",
  spanContext: () => ({ traceId: "trace", spanId: "span", traceFlags: 1 }),
  startTime: [1700000000, 0],
  endTime: [1700000001, 0],
  status: { code: 0 },
  attributes: {},
  events: [],
  instrumentationScope: { name: scope },
});

describe("OpikExporter - warning when no AI SDK spans arrive", () => {
  const setup = () => {
    const client = new Opik({ projectName: "test-project" });
    vi.spyOn(client.api.traces, "createTraces").mockImplementation(
      mockAPIFunction as never
    );
    const warn = vi.spyOn(logger, "warn").mockImplementation(() => undefined);

    return { exporter: new OpikExporter({ client }), warn };
  };

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("warns on shutdown when only other spans arrived", async () => {
    const { exporter, warn } = setup();

    await exporter.export([span("http")] as never, () => {});
    await exporter.shutdown();

    expect(warn).toHaveBeenCalledOnce();
    expect(warn).toHaveBeenCalledWith(
      expect.stringContaining("@ai-sdk/otel")
    );
  });

  it.each(["ai", "gen_ai", "eve"])(
    "does not warn after a span with scope %s",
    async (scope) => {
      const { exporter, warn } = setup();

      await exporter.export([span(scope)] as never, () => {});
      await exporter.shutdown();

      expect(warn).not.toHaveBeenCalled();
    }
  );
});

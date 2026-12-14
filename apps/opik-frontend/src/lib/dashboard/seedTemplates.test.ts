import { readFileSync, readdirSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";
import { METRIC_NAME_TYPE } from "@/api/projects/useProjectMetric";
import { DashboardState, WIDGET_TYPE } from "@/types/dashboard";
import { ProjectMetricsWidgetSchema } from "@/v2/pages-shared/dashboards/widgets/ProjectMetricsWidget/schema";
import { ProjectStatsCardWidgetSchema } from "@/v2/pages-shared/dashboards/widgets/ProjectStatsCardWidget/schema";
import { DASHBOARD_VERSION } from "./utils";
import { migrateDashboardConfig } from "./migrations";

const TEMPLATES_DIR = resolve(
  __dirname,
  "../../../../opik-backend/src/main/resources/dashboards",
);

const templates = readdirSync(TEMPLATES_DIR)
  .filter((file) => file.endsWith(".json"))
  .map((file) => ({
    file,
    template: JSON.parse(
      readFileSync(resolve(TEMPLATES_DIR, file), "utf8"),
    ) as {
      name: string;
      config: DashboardState;
    },
  }));

const CONFIG_SCHEMAS: Partial<
  Record<WIDGET_TYPE, { safeParse: (value: unknown) => { success: boolean } }>
> = {
  [WIDGET_TYPE.PROJECT_METRICS]: ProjectMetricsWidgetSchema,
  [WIDGET_TYPE.PROJECT_STATS_CARD]: ProjectStatsCardWidgetSchema,
};

describe("backend seed dashboard templates", () => {
  it("has at least one template", () => {
    expect(templates.length).toBeGreaterThan(0);
  });

  describe.each(templates)("$file", ({ template }) => {
    const widgets = template.config.sections.flatMap(
      (section) => section.widgets,
    );

    it("is on the current dashboard version and needs no migration", () => {
      expect(template.config.version).toBe(DASHBOARD_VERSION);
      expect(migrateDashboardConfig(template.config)).toEqual(template.config);
    });

    it("uses only known widget types with valid configs", () => {
      widgets.forEach((widget) => {
        expect(Object.values(WIDGET_TYPE)).toContain(widget.type);
        const schema = CONFIG_SCHEMAS[widget.type as WIDGET_TYPE];
        expect(
          schema ? schema.safeParse(widget.config).success : true,
          `${widget.title}: config no longer matches the ${widget.type} widget`,
        ).toBe(true);
      });
    });

    it("uses only known project metrics", () => {
      widgets
        .filter((widget) => widget.type === WIDGET_TYPE.PROJECT_METRICS)
        .forEach((widget) =>
          expect(Object.values(METRIC_NAME_TYPE)).toContain(
            (widget.config as { metricType: string }).metricType,
          ),
        );
    });

    it("lays out every widget of each section", () => {
      template.config.sections.forEach((section) => {
        expect(section.layout.map((item) => item.i).sort()).toEqual(
          section.widgets.map((widget) => widget.id).sort(),
        );
      });
    });
  });
});

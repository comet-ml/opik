import { DashboardTemplate, WIDGET_TYPE } from "@/types/dashboard";
import { DASHBOARD_VERSION } from "@/lib/dashboard/utils";
import { CHART_TYPE } from "@/constants/chart";
import { SquareActivity } from "lucide-react";

export const EXPERIMENT_COMPARISON_TEMPLATE: DashboardTemplate = {
  name: "Experiments overview",
  icon: SquareActivity,
  iconColor: "text-chart-pink",
  config: {
    version: DASHBOARD_VERSION,
    sections: [
      {
        id: "template-section-1",
        title: "Experiment feedback scores",
        widgets: [
          {
            id: "template-widget-1",
            title: "Feedback scores",
            type: WIDGET_TYPE.EXPERIMENTS_FEEDBACK_SCORES,
            config: {
              chartType: CHART_TYPE.radar,
              filters: [],
              groups: [],
              feedbackScores: [],
            },
          },
          {
            id: "template-widget-2",
            title: "Feedback scores distribution",
            type: WIDGET_TYPE.EXPERIMENTS_FEEDBACK_SCORES,
            config: {
              chartType: CHART_TYPE.bar,
              filters: [],
              groups: [],
              feedbackScores: [],
            },
          },
        ],
        layout: [
          {
            i: "template-widget-1",
            x: 0,
            y: 0,
            w: 2,
            h: 4,
          },
          {
            i: "template-widget-2",
            x: 2,
            y: 0,
            w: 4,
            h: 4,
          },
        ],
      },
    ],
    lastModified: Date.now(),
  },
};

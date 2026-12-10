import React from "react";
import {
  ChartBarBig,
  ChartLine,
  Hash,
  NotebookText,
  Trophy,
} from "lucide-react";
import CustomPentagon from "@/icons/custom-pentagon.svg?react";
import { CHART_TYPE } from "@/constants/chart";
import { WIDGET_TYPE } from "@/types/dashboard";

enum WIDGET_CATALOGUE_GROUP {
  TRACES = "Traces",
  EXPERIMENTS = "Experiments",
  TEXT = "Text",
}

export type WidgetCatalogueEntry = {
  id: string;
  group: WIDGET_CATALOGUE_GROUP;
  type: WIDGET_TYPE;
  chartType?: CHART_TYPE;
  label: string;
  description: string;
  icon: React.ComponentType<{ className?: string }>;
  tagClassName: string;
};

export const WIDGET_CATALOGUE: WidgetCatalogueEntry[] = [
  {
    id: "traces-line",
    group: WIDGET_CATALOGUE_GROUP.TRACES,
    type: WIDGET_TYPE.PROJECT_METRICS,
    chartType: CHART_TYPE.line,
    label: "Line chart",
    description: "Visualize trends in project metrics over time.",
    icon: ChartLine,
    tagClassName: "bg-[#22d3ee]",
  },
  {
    id: "traces-bar",
    group: WIDGET_CATALOGUE_GROUP.TRACES,
    type: WIDGET_TYPE.PROJECT_METRICS,
    chartType: CHART_TYPE.bar,
    label: "Bar chart",
    description: "Compare project metrics across groups.",
    icon: ChartBarBig,
    tagClassName: "bg-[#ec4899]",
  },
  {
    id: "traces-single-metric",
    group: WIDGET_CATALOGUE_GROUP.TRACES,
    type: WIDGET_TYPE.PROJECT_STATS_CARD,
    label: "Single metric",
    description: "Highlight key project numbers at a glance.",
    icon: Hash,
    tagClassName: "bg-[#a3e635]",
  },
  {
    id: "experiments-line",
    group: WIDGET_CATALOGUE_GROUP.EXPERIMENTS,
    type: WIDGET_TYPE.EXPERIMENTS_FEEDBACK_SCORES,
    chartType: CHART_TYPE.line,
    label: "Line chart",
    description: "Visualize experiment metrics over time or across runs.",
    icon: ChartLine,
    tagClassName: "bg-[#22d3ee]",
  },
  {
    id: "experiments-bar",
    group: WIDGET_CATALOGUE_GROUP.EXPERIMENTS,
    type: WIDGET_TYPE.EXPERIMENTS_FEEDBACK_SCORES,
    chartType: CHART_TYPE.bar,
    label: "Bar chart",
    description: "Compare experiment metrics side by side across runs.",
    icon: ChartBarBig,
    tagClassName: "bg-[#ec4899]",
  },
  {
    id: "experiments-radar",
    group: WIDGET_CATALOGUE_GROUP.EXPERIMENTS,
    type: WIDGET_TYPE.EXPERIMENTS_FEEDBACK_SCORES,
    chartType: CHART_TYPE.radar,
    label: "Radar chart",
    description: "Compare experiments across several metrics at once.",
    icon: CustomPentagon,
    tagClassName: "bg-[#f5d90a]",
  },
  {
    id: "experiments-leaderboard",
    group: WIDGET_CATALOGUE_GROUP.EXPERIMENTS,
    type: WIDGET_TYPE.EXPERIMENT_LEADERBOARD,
    label: "Leaderboard",
    description:
      "Rank and compare experiments across multiple metrics in a sortable table.",
    icon: Trophy,
    tagClassName: "bg-[#14b8a6]",
  },
  {
    id: "text-markdown",
    group: WIDGET_CATALOGUE_GROUP.TEXT,
    type: WIDGET_TYPE.TEXT_MARKDOWN,
    label: "Markdown",
    description:
      "Add markdown or text for explanations, labels, or annotations.",
    icon: NotebookText,
    tagClassName: "bg-[#a684ff]",
  },
];

export const WIDGET_CATALOGUE_GROUPS = Object.values(WIDGET_CATALOGUE_GROUP);

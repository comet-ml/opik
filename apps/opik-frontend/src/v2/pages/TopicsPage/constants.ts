export enum TOPICS_SORT {
  volume = "volume",
  growth = "growth",
}

export const SORT_LABELS: Record<TOPICS_SORT, string> = {
  [TOPICS_SORT.volume]: "Volume",
  [TOPICS_SORT.growth]: "Growth",
};

export const TOPICS_HINT =
  "Opik keeps up to 10 topics per project. Traces that fit none of them count as no topic.";
// The backend's total_traces: every trace of the window with a topic row, no topic included. A trace the labelling has
// not reached yet is not in it.
export const SHARE_HINT =
  "Share of the traces from the last 30 days that Opik has checked for topics, including traces with no topic.";
export const CHANGE_TITLE = "Share change: last 7 days vs the 7 days before";

// The label of today's point, drawn only while a project has no full labelled day.
export const TODAY_SO_FAR = "Today, so far";

export const PANEL_ID = "topic-panel";
// From this content width the panel sits next to the map; below it, the panel opens in a drawer.
export const WIDE_MIN_WIDTH = 820;

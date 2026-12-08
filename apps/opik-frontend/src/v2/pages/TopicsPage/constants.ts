export enum TOPICS_SORT {
  volume = "volume",
  growth = "growth",
  firstSeen = "first_seen",
}

export const SORT_LABELS: Record<TOPICS_SORT, string> = {
  [TOPICS_SORT.volume]: "Volume",
  [TOPICS_SORT.growth]: "Growth",
  [TOPICS_SORT.firstSeen]: "First seen",
};

export const CHANGE_TITLE = "Share change: last 7 days vs the 7 days before";

// The label of today's point, drawn only while a project has no full labelled day.
export const TODAY_SO_FAR = "Today, so far";

export const PANEL_ID = "topic-panel";
// From this content width the panel sits next to the map; below it, the panel opens in a drawer.
export const WIDE_MIN_WIDTH = 820;

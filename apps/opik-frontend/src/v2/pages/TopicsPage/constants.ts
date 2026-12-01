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

export const PANEL_ID = "topic-panel";
// A ready project shows the map only with this many traces in the window, the first build's threshold. The read API
// sends min_vectors only while collecting, so the page keeps its own copy.
export const MIN_TRACES_FOR_MAP = 100;
// From this content width the panel sits next to the map; below it, the panel opens in a drawer.
export const WIDE_MIN_WIDTH = 820;

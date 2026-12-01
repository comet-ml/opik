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

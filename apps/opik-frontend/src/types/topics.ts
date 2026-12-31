export enum PROJECT_TOPICS_STATUS {
  disabled = "disabled",
  collecting = "collecting",
  ready = "ready",
  // A read hit the backend's size guard. Arrives as a 200 and is final, never retried.
  too_large = "too_large",
}

export enum TOPICS_ATTEMPT_STATUS {
  running = "running",
  failed = "failed",
}

// The project's latest build with no saved run after it.
export interface TopicsAttempt {
  status: TOPICS_ATTEMPT_STATUS;
}

// One UTC day of a topic's 30-day series.
export interface TopicDayCount {
  day: string;
  count: number;
}

export interface TopicStats {
  id: string;
  name: string;
  definition: string;
  born: string;
  is_new: boolean;
  count: number;
  // count / total_traces, from 0 to 1.
  share: number;
  rank: number;
  series: TopicDayCount[];
}

// No topic (the API's `other`): only its series is read, to complete the project's total per day.
export interface OtherTopicStats {
  series: TopicDayCount[];
}

// What a trace is about, in one sentence written by a model when the trace was labelled.
export interface TraceSummary {
  trace_id: string;
  summary: string;
}

export interface ProjectTopics {
  status: PROJECT_TOPICS_STATUS;
  today: string;
  window_from: string;
  last_run_at?: string;
  vectors_in_window?: number;
  min_vectors?: number;
  // Collecting only; omitted when no build ran since the last saved run, or ever.
  attempt?: TopicsAttempt;
  total_traces?: number;
  labelled_from?: string;
  topics: TopicStats[];
  other?: OtherTopicStats;
}

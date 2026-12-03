// No topic (the API's `other`) in the traces filter: traces with no topic, or with a topic that is no longer live.
export const NO_TOPIC_ID = "00000000-0000-0000-0000-000000000000";
export const NO_TOPIC_LABEL = "No topic";
// Topics change once a night, and the server caches the read for 5 minutes.
export const TOPICS_STALE_TIME = 5 * 60 * 1000;

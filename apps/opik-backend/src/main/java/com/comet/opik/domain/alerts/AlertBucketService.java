package com.comet.opik.domain.alerts;

import com.comet.opik.api.AlertEventType;
import com.comet.opik.infrastructure.WebhookConfig;
import com.comet.opik.utils.JsonUtils;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.Builder;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RMapReactive;
import org.redisson.api.RScript;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.client.codec.StringCodec;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Service responsible for managing alert event buckets in Redis.
 * Buckets aggregate events by alert ID and event type for debouncing.
 *
 * This service is called by:
 * - Alert evaluation logic: to add events to buckets
 * - AlertJob: to retrieve, process, and delete buckets
 */
@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class AlertBucketService {

    private static final String BUCKET_KEY_PREFIX = "opik:alert_events:";
    private static final String BUCKET_INDEX_KEY = "opik:alert_events_index"; // ZSET: score=readyTimestamp, value=bucketKey
    private static final String EVENT_KEY_PREFIX = "event:"; // event:1, event:2, ... = [eventId, payload, userName]
    private static final String FIRST_SEEN_KEY = "firstSeen";
    private static final String WINDOW_SIZE_KEY = "windowSize";
    private static final String WORKSPACE_ID_KEY = "workspaceId";
    private static final String WORKSPACE_NAME_KEY = "workspaceName";

    // Previous format, with each list in one field. Only read, so that a deploy doesn't lose the buckets it finds. The
    // keys differ, so that instances still on the previous version don't process buckets they can't read.
    private static final String LEGACY_BUCKET_KEY_PREFIX = "opik:alert_bucket:";
    private static final String LEGACY_BUCKET_INDEX_KEY = "opik:alert_bucket_index";
    private static final String LEGACY_EVENT_IDS_KEY = "eventIds";
    private static final String LEGACY_PAYLOADS_KEY = "payloads";
    private static final String LEGACY_USER_NAMES_KEY = "userNames";

    /*
     * In these scripts, field names and values are JSON strings, as the Redis JSON codec stores them. Each script touches
     * the bucket or the index, not both, because Redis in cluster mode rejects scripts that use keys from different slots.
     */

    /** Appends an event, and starts the window if it is the first one. Returns when the bucket is ready to process. */
    private static final String APPEND_EVENT_SCRIPT = """
            local event = redis.call('HINCRBY', KEYS[1], '"lastEvent"', 1)
            redis.call('HSET', KEYS[1], '"event:' .. event .. '"', ARGV[1])
            if redis.call('HEXISTS', KEYS[1], '"firstSeen"') == 0 then
                redis.call('HSET', KEYS[1], '"firstSeen"', ARGV[2], '"windowSize"', ARGV[3],
                    '"workspaceId"', ARGV[4], '"workspaceName"', ARGV[5])
                redis.call('PEXPIRE', KEYS[1], ARGV[6])
            end
            return cjson.decode(redis.call('HGET', KEYS[1], '"firstSeen"'))
                + cjson.decode(redis.call('HGET', KEYS[1], '"windowSize"'))
            """;

    /**
     * Removes the events up to number ARGV[2], if the bucket is still the one that was read (same firstSeen). Events
     * added since then start a new window. Returns when the bucket is ready to process, or 0 if nothing is left.
     */
    private static final String REMOVE_EVENTS_SCRIPT = """
            local firstSeen = redis.call('HGET', KEYS[1], '"firstSeen"')
            if not firstSeen then
                return 0
            end
            if firstSeen == ARGV[1] then
                local event = tonumber(ARGV[2])
                if tonumber(redis.call('HGET', KEYS[1], '"lastEvent"') or 0) <= event then
                    redis.call('DEL', KEYS[1])
                    return 0
                end
                while redis.call('HDEL', KEYS[1], '"event:' .. event .. '"') == 1 do
                    event = event - 1
                end
                firstSeen = ARGV[3]
                redis.call('HSET', KEYS[1], '"firstSeen"', firstSeen, '"windowSize"', ARGV[4])
                redis.call('PEXPIRE', KEYS[1], ARGV[5])
            end
            return cjson.decode(firstSeen) + cjson.decode(redis.call('HGET', KEYS[1], '"windowSize"'))
            """;

    /** Removes bucket ARGV[1] from the index, unless it is there for a later window than one ready at ARGV[2]. */
    private static final String REMOVE_FROM_INDEX_SCRIPT = """
            local readyTimestamp = redis.call('ZSCORE', KEYS[1], ARGV[1])
            if readyTimestamp and tonumber(readyTimestamp) <= tonumber(ARGV[2]) then
                return redis.call('ZREM', KEYS[1], ARGV[1])
            end
            return 0
            """;

    private final @NonNull RedissonReactiveClient redissonClient;
    private final @NonNull WebhookConfig webhookConfig;

    /**
     * Adds an event to an alert bucket.
     * If this is the first event for this alert+event type combination,
     * the current timestamp, debouncing window size, workspace ID, and workspace name are stored.
     * This ensures that configuration changes do not affect existing buckets.
     *
     * @param alertId the alert ID
     * @param workspaceId the workspace ID for the alert
     * @param workspaceName the workspace name for the alert
     * @param eventType the event type
     * @param eventId the event ID to add
     * @param payload the event payload to add
     * @param userName the user name associated with the event
     * @return Mono that completes when the event is added
     */
    public Mono<Void> addEventToBucket(
            @NonNull UUID alertId,
            @NonNull String workspaceId,
            @NonNull String workspaceName,
            @NonNull AlertEventType eventType,
            @NonNull String eventId,
            @NonNull String payload,
            @NonNull String userName) {

        String bucketKey = generateBucketKey(alertId, eventType);
        var debouncing = webhookConfig.getDebouncing();

        log.debug("Adding event '{}' with payload to bucket '{}' for alert '{}' and type '{}'",
                eventId, bucketKey, alertId, eventType);

        // The script runs atomically, so concurrent events can't overwrite each other
        return runScript(APPEND_EVENT_SCRIPT, bucketKey,
                toStoredValue(JsonUtils.writeValueAsString(List.of(eventId, payload, userName))),
                toStoredValue(Instant.now().toEpochMilli()),
                toStoredValue(debouncing.getWindowSize().toMilliseconds()),
                toStoredValue(workspaceId),
                toStoredValue(workspaceName),
                debouncing.getBucketTtl().toMilliseconds())
                .flatMap(readyTimestamp -> addBucketToIndex(bucketKey, readyTimestamp))
                .doOnSuccess(__ -> log.info("Successfully added event '{}' to bucket '{}'", eventId, bucketKey))
                .doOnError(error -> log.error("Failed to add event '{}' to bucket '{}': {}",
                        eventId, bucketKey, error.getMessage(), error));
    }

    private Mono<Long> runScript(String script, String key, Object... args) {
        return Mono.defer(() -> redissonClient.getScript(StringCodec.INSTANCE)
                .eval(RScript.Mode.READ_WRITE, script, RScript.ReturnType.LONG, List.of(key), args));
    }

    private static String toStoredValue(Object value) {
        return JsonUtils.writeValueAsString(value.toString());
    }

    /**
     * Adds a bucket key to the index with its ready timestamp as the score.
     * This allows efficient retrieval of buckets ready to be processed.
     * Also sets/renews the TTL on the index to 2x the bucket TTL duration.
     *
     * Note: If the index doesn't exist yet (first bucket or after expiration),
     * the add() operation will automatically create it, and expire() will set its TTL.
     *
     * @param bucketKey the bucket key
     * @param readyTimestamp the timestamp when the bucket will be ready (firstSeen + windowSize)
     * @return Mono that completes when the bucket is added to the index
     */
    private Mono<Void> addBucketToIndex(String bucketKey, double readyTimestamp) {
        var index = redissonClient.getScoredSortedSet(indexKey(bucketKey));
        long indexTtlMillis = webhookConfig.getDebouncing().getBucketTtl().toMilliseconds() * 2;

        // Never moves a bucket to an earlier time: the timestamp is outdated if the bucket started a new window meanwhile
        return index.addIfGreater(readyTimestamp, bucketKey)
                .flatMap(added -> {
                    if (added) {
                        log.debug("Added bucket '{}' to index with ready timestamp '{}'", bucketKey, readyTimestamp);
                    } else {
                        log.debug("Bucket '{}' already exists in index", bucketKey);
                    }
                    // Set/renew TTL on the index to keep it alive as long as there's activity
                    // This works whether the index was just created or already existed
                    return index.expire(java.time.Duration.ofMillis(indexTtlMillis));
                })
                .doOnError(error -> log.error("Failed to add bucket '{}' to index: {}",
                        bucketKey, error.getMessage(), error))
                .then();
    }

    /**
     * Removes a bucket key from the index, unless a new window started for it.
     * Also renews the TTL on the index to 2x the bucket TTL duration.
     *
     * @param bucketKey the bucket key to remove
     * @param readyTimestamp when the removed window was ready; entries with a later timestamp are kept
     * @return Mono that completes when the bucket is removed from the index
     */
    private Mono<Void> removeBucketFromIndex(String bucketKey, long readyTimestamp) {
        var index = redissonClient.getScoredSortedSet(indexKey(bucketKey));
        long indexTtlMillis = webhookConfig.getDebouncing().getBucketTtl().toMilliseconds() * 2;

        return runScript(REMOVE_FROM_INDEX_SCRIPT, indexKey(bucketKey), toStoredValue(bucketKey), readyTimestamp)
                .flatMap(removed -> {
                    if (removed == 1) {
                        log.debug("Removed bucket '{}' from index", bucketKey);
                    } else {
                        log.debug("Bucket '{}' was not in index or has a new window", bucketKey);
                    }
                    // Renew TTL on the index to keep it alive as long as there's activity
                    return index.expire(java.time.Duration.ofMillis(indexTtlMillis));
                })
                .doOnError(error -> log.error("Failed to remove bucket '{}' from index: {}",
                        bucketKey, error.getMessage(), error))
                .then();
    }

    /**
     * Retrieves all bucket keys that are ready to be processed using an indexed lookup.
     * Uses a Redis Sorted Set (ZSET) to efficiently query buckets by their ready timestamp.
     * This is O(log(N) + M) where N is total buckets and M is ready buckets,
     * much better than the previous O(N) full keyspace scan.
     *
     * A bucket is ready if its stored ready timestamp (firstSeen + windowSize) <= now.
     * This ensures that configuration changes do not affect existing buckets:
     * - Old buckets continue to use their original window size
     * - New buckets created after config change use the new window size
     *
     * The index itself has a TTL (2x bucket TTL) that's renewed on each add/remove operation.
     * If there's no activity, the entire index expires automatically.
     *
     * @return Flux of bucket keys ready for processing
     */
    public Flux<String> getBucketsReadyToProcess() {
        long nowMillis = Instant.now().toEpochMilli();

        log.debug("Checking for buckets ready to process using indexed lookup (up to timestamp: '{}')", nowMillis);

        // Query the sorted set for all buckets with score <= now
        // This is O(log(N) + M) instead of O(N) for scanning all keys
        return Flux.just(LEGACY_BUCKET_INDEX_KEY, BUCKET_INDEX_KEY)
                .concatMap(indexKey -> redissonClient.getScoredSortedSet(indexKey)
                        .valueRange(Double.NEGATIVE_INFINITY, true, nowMillis, true))
                .concatMap(collection -> Flux.fromIterable(collection)
                        .map(Object::toString))
                .doOnComplete(() -> log.debug("Finished checking for buckets ready to process"))
                .doOnError(
                        error -> log.error("Failed to check for buckets using index: {}", error.getMessage(), error));
    }

    /**
     * Retrieves complete bucket data including event IDs, payloads, user names, firstSeen timestamp, window size, workspace ID, and workspace name.
     *
     * @param bucketKey the bucket key
     * @return Mono containing BucketData with all bucket information
     */
    public Mono<BucketData> getBucketData(@NonNull String bucketKey) {
        RMapReactive<String, Object> bucket = redissonClient.getMap(bucketKey);

        // One command, so that events added meanwhile are either read completely or not at all
        return bucket.readAllMap()
                .filter(fields -> fields.containsKey(FIRST_SEEN_KEY))
                .flatMap(fields -> Mono.fromCallable(() -> toBucketData(fields)))
                .doOnNext(
                        data -> log.debug(
                                "Retrieved bucket data for '{}': {} events, {} payloads, {} userNames, firstSeen={}, windowSize={}ms, workspaceId='{}', workspaceName='{}'",
                                bucketKey, data.eventIds().size(), data.payloads().size(), data.userNames().size(),
                                data.firstSeen(), data.windowSize(), data.workspaceId(), data.workspaceName()))
                .doOnError(error -> log.error("Failed to retrieve bucket data for '{}': {}",
                        bucketKey, error.getMessage(), error));
    }

    private static BucketData toBucketData(Map<String, Object> fields) {
        List<String> eventIds = readLegacyList(fields, LEGACY_EVENT_IDS_KEY);
        List<String> payloads = readLegacyList(fields, LEGACY_PAYLOADS_KEY);
        List<String> userNames = readLegacyList(fields, LEGACY_USER_NAMES_KEY);

        List<Long> eventNumbers = fields.keySet().stream()
                .filter(field -> field.startsWith(EVENT_KEY_PREFIX))
                .map(field -> Long.valueOf(field.substring(EVENT_KEY_PREFIX.length())))
                .sorted()
                .toList();
        for (Long eventNumber : eventNumbers) {
            List<String> event = readList((String) fields.get(EVENT_KEY_PREFIX + eventNumber));
            eventIds.add(event.get(0));
            payloads.add(event.get(1));
            userNames.add(event.get(2));
        }

        return BucketData.builder()
                .eventIds(eventIds)
                .payloads(payloads)
                .userNames(userNames)
                .lastEvent(eventNumbers.isEmpty() ? 0 : eventNumbers.getLast())
                .firstSeen(Long.parseLong((String) fields.get(FIRST_SEEN_KEY)))
                .windowSize(Long.parseLong((String) fields.get(WINDOW_SIZE_KEY)))
                .workspaceId((String) fields.get(WORKSPACE_ID_KEY))
                .workspaceName((String) fields.get(WORKSPACE_NAME_KEY))
                .build();
    }

    private static List<String> readLegacyList(Map<String, Object> fields, String field) {
        return new ArrayList<>(readList((String) fields.getOrDefault(field, "[]")));
    }

    private static List<String> readList(String json) {
        return JsonUtils.readCollectionValue(json, List.class, String.class);
    }

    /**
     * Data class to hold complete bucket information. {@code lastEvent} is the number of the last event read.
     */
    @Builder
    public record BucketData(@NonNull List<String> eventIds, @NonNull List<String> payloads,
            @NonNull List<String> userNames, long lastEvent, long firstSeen, long windowSize,
            @NonNull String workspaceId, @NonNull String workspaceName) {
    }

    /**
     * Removes the processed events from a bucket, and the bucket itself if no other events are left.
     * Events added after the bucket was read are kept, and start a new window.
     *
     * @param bucketKey the bucket key to remove the events from
     * @param processed the bucket data that was processed
     * @return Mono that completes when the processed events are removed
     */
    public Mono<Void> removeProcessedEvents(@NonNull String bucketKey, @NonNull BucketData processed) {
        return removeEvents(bucketKey, processed.firstSeen(), processed.lastEvent(),
                processed.firstSeen() + processed.windowSize());
    }

    /**
     * Removes a bucket that expired before it was processed from the index.
     *
     * @param bucketKey the bucket key to remove
     * @return Mono that completes when the bucket is removed from the index
     */
    public Mono<Void> removeExpiredBucket(@NonNull String bucketKey) {
        // No bucket has this firstSeen, so one created in the meantime is left as it is
        return removeEvents(bucketKey, 0, 0, Instant.now().toEpochMilli());
    }

    private Mono<Void> removeEvents(String bucketKey, long firstSeen, long lastEvent, long readyTimestamp) {
        var debouncing = webhookConfig.getDebouncing();

        // The index goes last: if a step fails, the bucket is still in the index and the next job run retries it
        return runScript(REMOVE_EVENTS_SCRIPT, bucketKey,
                toStoredValue(firstSeen),
                lastEvent,
                toStoredValue(Instant.now().toEpochMilli()),
                toStoredValue(debouncing.getWindowSize().toMilliseconds()),
                debouncing.getBucketTtl().toMilliseconds())
                .flatMap(newReadyTimestamp -> {
                    if (newReadyTimestamp == 0) {
                        log.info("Bucket '{}' has no events left, removing it from the index", bucketKey);
                        return removeBucketFromIndex(bucketKey, readyTimestamp);
                    }
                    log.info("Bucket '{}' got new events while it was processed, keeping them", bucketKey);
                    return addBucketToIndex(bucketKey, newReadyTimestamp);
                })
                .doOnError(error -> log.error("Failed to remove processed events from bucket '{}': {}",
                        bucketKey, error.getMessage(), error));
    }

    /**
     * Parses alert ID and event type from a bucket key.
     *
     * @param bucketKey the bucket key in format "opik:alert_events:{alertId}:{eventType}"
     * @return array with [alertId, eventType]
     */
    public String[] parseBucketKey(@NonNull String bucketKey) {
        String prefix = isLegacy(bucketKey) ? LEGACY_BUCKET_KEY_PREFIX : BUCKET_KEY_PREFIX;
        String withoutPrefix = bucketKey.substring(prefix.length());
        return withoutPrefix.split(":", 2);
    }

    /**
     * Generates a bucket key for a given alert ID and event type.
     *
     * @param alertId the alert ID
     * @param eventType the event type
     * @return the bucket key in format "opik:alert_events:{alertId}:{eventType}"
     */
    private String generateBucketKey(@NonNull UUID alertId, @NonNull AlertEventType eventType) {
        return BUCKET_KEY_PREFIX + alertId + ":" + eventType.getValue();
    }

    private static String indexKey(String bucketKey) {
        return isLegacy(bucketKey) ? LEGACY_BUCKET_INDEX_KEY : BUCKET_INDEX_KEY;
    }

    private static boolean isLegacy(String bucketKey) {
        return bucketKey.startsWith(LEGACY_BUCKET_KEY_PREFIX);
    }
}

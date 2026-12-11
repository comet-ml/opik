package com.comet.opik.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import lombok.Builder;

import java.time.Instant;
import java.util.UUID;

/**
 * A training run's {@code metadata} JSON: what this side wrote at the run's start, and what opik-inference's view of
 * the run said last. Nothing in it is read by a query, and nothing in it is an S3 read: the adapter's files and its
 * manifest are opik-inference's to read.
 *
 * @param layout the version of the key layout the run's files were written with, {@link #LAYOUT}
 * @param datasetRunId the run whose dataset key this run trains on: itself for a first attempt, the first attempt for
 *                     a retry, which trains on the same file
 * @param dataset the stats of that dataset, counted when the file was uploaded; a retry carries its first attempt's
 * @param submittedAt when opik-inference accepted the run; null while no submit has succeeded
 * @param detail the view's detail, for people, never parsed
 * @param retryable the view's, once the run failed: whether training again, as a new run, may work
 * @param startedAt the view's: when a machine started training
 * @param epochsCompleted the view's
 * @param partial the view's: the adapter is from a checkpoint short of the full training
 * @param metrics the view's, as sent: rows, train loss, and the trained and base classifiers on the held-out rows
 */
@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record GuardrailTrainingRunMetadata(
        Integer layout,
        UUID datasetRunId,
        DatasetStats dataset,
        Instant submittedAt,
        String detail,
        Boolean retryable,
        Instant startedAt,
        Integer epochsCompleted,
        Boolean partial,
        JsonNode metrics) {

    public static final int LAYOUT = 1;

    /** A first attempt's metadata: its own dataset, written in the current layout. */
    public static GuardrailTrainingRunMetadata firstAttempt(UUID runId, DatasetStats dataset) {
        return builder().layout(LAYOUT).datasetRunId(runId).dataset(dataset).build();
    }

    /** What a run's dataset holds: the valid rows, in all and per label, and the bytes stored for the trainer. */
    @Builder
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record DatasetStats(Integer rows, Integer rowsYes, Integer rowsNo, Long bytes) {
    }
}

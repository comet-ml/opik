package com.comet.opik.domain;

import com.comet.opik.api.Column;
import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.DatasetItemSource;
import com.comet.opik.api.EvaluatorItem;
import com.comet.opik.api.ExecutionPolicy;
import com.comet.opik.api.ExperimentItem;
import com.comet.opik.api.VisibilityMode;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.SentinelTranslation;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.r2dbc.spi.Result;
import io.r2dbc.spi.Row;
import io.r2dbc.spi.RowMetadata;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;

import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.comet.opik.api.Column.ColumnType;
import static com.comet.opik.domain.CommentResultMapper.getComments;
import static com.comet.opik.domain.FeedbackScoreMapper.getFeedbackScores;
import static com.comet.opik.utils.ValidationUtils.CLICKHOUSE_FIXED_STRING_UUID_FIELD_NULL_VALUE;
import static java.util.function.Predicate.not;
import static java.util.stream.Collectors.toMap;

@Slf4j
public class DatasetItemResultMapper {

    private static final int COMMENT_INDEX = 11;
    /** Tuple index for execution_policy, added after description (index 17) in the experiment_items_array */
    private static final int EXECUTION_POLICY_INDEX = 18;
    private static final int ASSERTIONS_INDEX = 19;
    // Only the dataset experiment-item stream sends it: its rows aren't nested under their dataset item
    private static final int DATASET_ITEM_DATA_INDEX = 20;
    private static final int PAIR_TRIAL_ORDINAL_INDEX = 20;

    private DatasetItemResultMapper() {
    }

    static List<ExperimentItem> getExperimentItems(List[] experimentItemsArrays) {
        return getExperimentItems(experimentItemsArrays, false);
    }

    private static List<ExperimentItem> getExperimentItems(List[] experimentItemsArrays, boolean pair) {
        if (ArrayUtils.isEmpty(experimentItemsArrays)) {
            return null;
        }

        var experimentItems = Arrays.stream(experimentItemsArrays)
                .filter(experimentItem -> CollectionUtils.isNotEmpty(experimentItem) &&
                        !CLICKHOUSE_FIXED_STRING_UUID_FIELD_NULL_VALUE.equals(experimentItem.get(2).toString()))
                .map(experimentItem -> {
                    var item = ExperimentItem.builder()
                            .id(UUID.fromString(experimentItem.get(0).toString()))
                            .experimentId(UUID.fromString(experimentItem.get(1).toString()))
                            .datasetItemId(UUID.fromString(experimentItem.get(2).toString()))
                            .traceId(UUID.fromString(experimentItem.get(3).toString()))
                            .input(getJsonNodeOrNull(experimentItem.get(4)))
                            .output(getJsonNodeOrNull(experimentItem.get(5)))
                            .traceMetadata(getJsonNodeOrNull(experimentItem.get(16)))
                            .feedbackScores(getFeedbackScores(experimentItem.get(6)))
                            .createdAt(Instant.parse(experimentItem.get(7).toString()))
                            .lastUpdatedAt(Instant.parse(experimentItem.get(8).toString()))
                            .createdBy(experimentItem.get(9).toString())
                            .lastUpdatedBy(experimentItem.get(10).toString())
                            .comments(
                                    experimentItem.size() > COMMENT_INDEX ? getComments(experimentItem.get(11)) : null)
                            .duration((Double) experimentItem.get(12))
                            .totalEstimatedCost(getTotalEstimatedCost(experimentItem))
                            .usage(getUsage(experimentItem))
                            .traceVisibilityMode(Optional.ofNullable(experimentItem.get(15))
                                    .map(Object::toString)
                                    .filter(StringUtils::isNotBlank)
                                    .flatMap(VisibilityMode::fromString)
                                    .orElse(null))
                            .description(Optional.ofNullable(experimentItem.get(17))
                                    .map(Object::toString)
                                    .filter(StringUtils::isNotBlank)
                                    .orElse(null))
                            .executionPolicy(experimentItem.size() > EXECUTION_POLICY_INDEX
                                    ? ExecutionPolicyMapper.fromJson(
                                            Optional.ofNullable(experimentItem.get(EXECUTION_POLICY_INDEX))
                                                    .map(Object::toString)
                                                    .orElse(null))
                                    : null)
                            .datasetItemData(!pair && experimentItem.size() > DATASET_ITEM_DATA_INDEX
                                    ? toData(experimentItem.get(DATASET_ITEM_DATA_INDEX))
                                    : null)
                            .trialOrdinal(pair ? getTrialOrdinal(experimentItem) : null)
                            .build();
                    var assertionsJson = experimentItem.size() > ASSERTIONS_INDEX
                            ? Optional.ofNullable(experimentItem.get(ASSERTIONS_INDEX)).map(Object::toString)
                                    .orElse(null)
                            : null;
                    return AssertionResultMapper.enrichWithAssertions(item, assertionsJson);
                })
                .toList();

        return experimentItems.isEmpty() ? null : experimentItems;
    }

    private static Integer getTrialOrdinal(List experimentItem) {
        var ordinal = ((Number) experimentItem.get(PAIR_TRIAL_ORDINAL_INDEX)).intValue();
        return ordinal >= 0 ? ordinal : null;
    }

    private static BigDecimal getTotalEstimatedCost(List experimentItem) {
        return Optional.ofNullable(experimentItem.get(13))
                .map(value -> (BigDecimal) value)
                .filter(value -> value.compareTo(BigDecimal.ZERO) > 0)
                .orElse(null);
    }

    private static Map<String, Long> getUsage(List experimentItem) {
        return Optional.ofNullable(experimentItem.get(14))
                .map(value -> (Map<String, Long>) value)
                .filter(not(Map::isEmpty))
                .orElse(null);

    }

    static JsonNode getJsonNodeOrNull(Object field) {
        if (null == field || StringUtils.isBlank(field.toString())) {
            return null;
        }
        return JsonUtils.getJsonNodeFromStringWithFallback(field.toString());
    }

    private static Set<Column> mapColumnsField(Map<String, String[]> row, String filterField) {
        return Optional.ofNullable(row).orElse(Map.of())
                .entrySet()
                .stream()
                .map(columnArray -> Column.builder().name(columnArray.getKey())
                        .types(Arrays.stream(mapColumnType(columnArray.getValue())).collect(Collectors.toSet()))
                        .filterFieldPrefix(filterField)
                        .build())
                .collect(Collectors.toSet());
    }

    private static ColumnType[] mapColumnType(String[] values) {
        return Arrays.stream(values)
                .map(value -> switch (value) {
                    case "String" -> ColumnType.STRING;
                    case "Int64", "Float64", "UInt64", "Double" -> ColumnType.NUMBER;
                    case "Object" -> ColumnType.OBJECT;
                    case "Array" -> ColumnType.ARRAY;
                    case "Bool" -> ColumnType.BOOLEAN;
                    default -> ColumnType.NULL;
                })
                .toArray(ColumnType[]::new);
    }

    public static Publisher<DatasetItem> mapItem(Result results) {
        return results.map(DatasetItemResultMapper::buildItemFromRow);
    }

    public static DatasetItem buildItemFromRow(Row row, RowMetadata rowMetadata) {
        return buildItemFromRow(row, rowMetadata, false);
    }

    static DatasetItem buildItemFromRow(Row row, RowMetadata rowMetadata, boolean pair) {
        Map<String, JsonNode> data = getData(row);

        var id = row.get("id", UUID.class);
        // Check if dataset_item_id column exists in the result (only present for versioned items)
        // Fallback to the id if missing
        UUID datasetItemId = id;
        if (rowMetadata.contains("dataset_item_id")) {
            datasetItemId = Optional.ofNullable(row.get("dataset_item_id", String.class))
                    .filter(s -> !s.isBlank())
                    .map(UUID::fromString)
                    .orElse(id);
        }

        var experimentItems = getExperimentItems(row.get("experiment_items_array", List[].class), pair);

        return DatasetItem.builder()
                .id(id)
                .data(data)
                .description(getDescription(row, rowMetadata))
                .source(Optional.ofNullable(row.get("source", String.class))
                        .map(DatasetItemSource::fromString)
                        .orElse(null))
                .traceId(Optional.ofNullable(row.get("trace_id", String.class))
                        .filter(s -> !s.isBlank())
                        .map(UUID::fromString)
                        .orElse(null))
                .spanId(Optional.ofNullable(row.get("span_id", String.class))
                        .filter(s -> !s.isBlank())
                        .map(UUID::fromString)
                        .orElse(null))
                .datasetId(Optional.ofNullable(row.get("dataset_id", String.class))
                        .filter(s -> !s.isBlank())
                        .map(UUID::fromString)
                        .orElse(null))
                .tags(Optional.ofNullable(row.get("tags", String[].class))
                        .map(Arrays::asList)
                        .map(Set::copyOf)
                        .orElse(null))
                .evaluators(getEvaluators(row, rowMetadata))
                .executionPolicy(getExecutionPolicy(row, rowMetadata))
                .datasetItemId(datasetItemId)
                .experimentItems(experimentItems)
                .runSummariesByExperiment(AssertionResultMapper.computeRunSummaries(experimentItems))
                .lastUpdatedAt(nullIfEpoch(row.get("last_updated_at", Instant.class)))
                .createdAt(nullIfEpoch(row.get("created_at", Instant.class)))
                .createdBy(row.get("created_by", String.class))
                .lastUpdatedBy(row.get("last_updated_by", String.class))
                .build();
    }

    static Instant nullIfEpoch(Instant instant) {
        return SentinelTranslation.epochToNull(instant);
    }

    private static final TypeReference<List<EvaluatorItem>> EVALUATOR_LIST_TYPE = new TypeReference<>() {
    };

    static List<EvaluatorItem> getEvaluators(Row row, RowMetadata rowMetadata) {
        if (!rowMetadata.contains("evaluators")) {
            return null;
        }
        return Optional.ofNullable(row.get("evaluators", String.class))
                .filter(s -> !s.isBlank() && !EvaluatorItem.EMPTY_LIST_JSON.equals(s))
                .map(value -> parseEvaluators(value, row.get("id", String.class),
                        row.get("dataset_id", String.class)))
                .orElse(null);
    }

    // A row whose mapping function throws is silently dropped by the ClickHouse r2dbc driver,
    // making the whole item vanish from the list. Degrade to null only on unparseable JSON
    // (UncheckedIOException is what JsonUtils.readValue throws) so the item stays visible without
    // its assertions; any other exception propagates instead of masking an unrelated bug.
    private static List<EvaluatorItem> parseEvaluators(String value, String datasetItemId, String datasetId) {
        try {
            return JsonUtils.readValue(value, EVALUATOR_LIST_TYPE);
        } catch (UncheckedIOException e) {
            log.warn("Failed to parse stored evaluators JSON for dataset item '{}' (dataset '{}'); "
                    + "returning null evaluators", datasetItemId, datasetId, e);
            return null;
        }
    }

    static String getDescription(Row row, RowMetadata rowMetadata) {
        if (!rowMetadata.contains("description")) {
            return null;
        }
        return Optional.ofNullable(row.get("description", String.class))
                .filter(s -> !s.isBlank())
                .orElse(null);
    }

    static ExecutionPolicy getExecutionPolicy(Row row, RowMetadata rowMetadata) {
        if (!rowMetadata.contains("execution_policy")) {
            return null;
        }
        return Optional.ofNullable(row.get("execution_policy", String.class))
                .filter(s -> !s.isBlank())
                .map(s -> JsonUtils.readValue(s, ExecutionPolicy.class))
                .orElse(null);
    }

    private static Map<String, JsonNode> getData(Row row) {
        if (row.getMetadata().contains("data_final")) {
            return toData(row.get("data_final", Map.class));
        }
        return toData(row.get("data", Map.class));
    }

    private static Map<String, JsonNode> toData(Object rawData) {
        return Optional.ofNullable((Map<?, ?>) rawData)
                .filter(s -> !s.isEmpty())
                .map(value -> (Map<String, String>) value)
                .stream()
                .map(Map::entrySet)
                .flatMap(Collection::stream)
                .map(entry -> Map.entry(entry.getKey(), JsonUtils.getJsonNodeFromStringWithFallback(entry.getValue())))
                .collect(toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    static Map<String, String> getOrDefault(Map<String, JsonNode> data) {
        return Optional.ofNullable(data)
                .filter(not(Map::isEmpty))
                .stream()
                .map(Map::entrySet)
                .flatMap(Collection::stream)
                .map(entry -> Map.entry(entry.getKey(), entry.getValue().toString()))
                .collect(toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    static String getOrDefault(UUID value) {
        return Optional.ofNullable(value).map(UUID::toString).orElse("");
    }

    private static Long extractCountFromResult(Row row) {
        return row.get("count", Long.class);
    }

    private static Map<String, String[]> extractColumnsField(Row row) {
        return row.get("columns", Map.class);
    }

    static Publisher<Long> mapCount(Result result) {
        return result.map((row, rowMetadata) -> extractCountFromResult(row));
    }

    static Mono<Set<Column>> mapColumns(Result result, String filterFieldPrefix) {
        return Mono.from(result.map((row, rowMetadata) -> {
            Map<String, String[]> columnsMap = extractColumnsField(row);
            return DatasetItemResultMapper.mapColumnsField(columnsMap, filterFieldPrefix);
        }));
    }

    /**
     * The write-side counterparts of {@link #getEvaluators}. Shared rather than private to the DAO
     * because both write paths need them and must not drift: the R2DBC binder and
     * {@code DatasetItemVersionJsonRowMapper} call the same two. Keeping them here also stops the JSON
     * mapper depending on the DAO that calls it.
     */
    static String serializeEvaluators(List<EvaluatorItem> evaluators) {
        if (evaluators == null || evaluators.isEmpty()) {
            return EvaluatorItem.EMPTY_LIST_JSON;
        }
        return JsonUtils.writeValueAsString(evaluators);
    }

    static String serializeExecutionPolicy(ExecutionPolicy executionPolicy) {
        if (executionPolicy == null) {
            return "";
        }
        return JsonUtils.writeValueAsString(executionPolicy);
    }
}

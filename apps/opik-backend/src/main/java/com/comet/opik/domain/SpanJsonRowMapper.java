package com.comet.opik.domain;

import com.comet.opik.api.Span;
import com.comet.opik.infrastructure.db.JsonRowValues;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.TruncationUtils;
import com.comet.opik.utils.UsageUtils;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;

import static com.comet.opik.utils.SentinelTranslation.nullToEpoch;
import static com.comet.opik.utils.SentinelTranslation.nullToNaN;

/**
 * Builds the {@code JSONEachRow} row for a span.
 *
 * <p>Replaced the parameter binding of {@code SpanDAO}'s former R2DBC insert, and must write the same
 * cells it did. At 28 columns this is the widest of the trace/span pair, so it is where the driver's
 * per-name linear scan
 * costs most.
 *
 * <p>Three places where matching the binder matters more than looking tidy:
 * <ul>
 * <li>{@code metadata} uses {@code JsonNode.toString()}, <b>not</b> {@code TruncationUtils.toJsonString}
 * as {@code input} / {@code output} do. That asymmetry is in the binder; reproducing it is the point.</li>
 * <li>{@code total_estimated_cost_version} is stamped only when the cost was <em>computed here</em>, as
 * {@code CostVersion.of} decides: a positive cost always, a zero only as {@code 1.1;o<n>} (the organization's
 * rows priced it) or {@code 1.1;fb} (its prices failed to load for a span with usage). A caller-supplied
 * cost, or any other computed zero, leaves it empty.</li>
 * <li>{@code end_time} and {@code ttft} are mid-migration: {@code Nullable} until
 * {@code spanColumnsNonNullable} flips, epoch / NaN sentinels after. Both states are live in different
 * environments, so this mirrors {@code bindEpochSentinel} / {@code bindNanSentinel} branch for branch.</li>
 * </ul>
 *
 * <p>Config reaches this mapper as arguments rather than through the DAO, so a row mapper never depends
 * on the DAO that calls it.
 */
@UtilityClass
class SpanJsonRowMapper {

    /**
     * @param cost               the resolved cost — supplied by the caller because deriving it needs the
     *                           DAO's cost model.
     * @param costVersion        the cost-model version to stamp, or {@code ""}. Resolved by the caller
     *                           with {@code CostVersion.of}, and only for a cost computed there rather than
     *                           supplied on the span.
     * @param nonNullableColumns {@code spanColumnsNonNullable} — whether {@code end_time} / {@code ttft}
     *                           have been migrated off {@code Nullable} to their sentinels.
     * @param truncationSize     {@code responseFormatting.truncationSize}. Non-positive leaves the column
     *                           out so its DDL default applies, matching the binder's {@code bindNull}.
     * @param streamPayloads     {@code databaseAnalytics.streamPayloads}: false writes {@code input} / {@code output}
     *                           and their slim copies as escaped strings (the string path).
     * @param nowForBatch        fallback for an absent {@code last_updated_at}, already rendered.
     *                           Resolved AND formatted once per batch by the caller, so a
     *                           batch-invariant value is not reformatted per row.
     */
    ObjectNode toJsonRow(@NonNull Span span, @NonNull String userName, @NonNull String workspaceId,
            @NonNull String nowForBatch, @NonNull BigDecimal cost, @NonNull String costVersion,
            boolean nonNullableColumns, int truncationSize, boolean streamPayloads) {

        var node = JsonUtils.createObjectNode();

        node.put("id", span.id().toString());
        node.put("project_id", span.projectId().toString());
        node.put("workspace_id", workspaceId);
        node.put("trace_id", span.traceId().toString());
        // String DEFAULT '', not Nullable: an absent parent is "" rather than a JSON null.
        node.put("parent_span_id", span.parentSpanId() != null ? span.parentSpanId().toString() : "");
        node.put("name", StringUtils.defaultIfBlank(span.name(), ""));
        node.put("type", Objects.toString(span.type(), SpanType.UNKNOWN_VALUE));
        node.put("start_time", span.startTime().toString());

        if (nonNullableColumns) {
            node.put("end_time", nullToEpoch(span.endTime()).toString());
        } else if (span.endTime() != null) {
            node.put("end_time", span.endTime().toString());
        } else {
            node.putNull("end_time");
        }

        // Streamed: each with its *_slim column, written from the node when the row is serialized. Otherwise escaped
        // strings, each slim copy reparsed from its full string.
        if (streamPayloads) {
            JsonRowValues.putJsonWithSlim(node, "input", "input_slim", span.input());
            JsonRowValues.putJsonWithSlim(node, "output", "output_slim", span.output());
        } else {
            String inputValue = TruncationUtils.toJsonString(span.input());
            String outputValue = TruncationUtils.toJsonString(span.output());
            node.put("input", inputValue);
            node.put("output", outputValue);
            node.put("input_slim", TruncationUtils.createSlimJsonString(inputValue));
            node.put("output_slim", TruncationUtils.createSlimJsonString(outputValue));
        }
        // toString(), not toJsonString() -- see the class javadoc. Matches the binder.
        node.put("metadata", span.metadata() != null ? span.metadata().toString() : "");
        node.put("model", StringUtils.defaultIfBlank(span.model(), ""));
        node.put("provider", StringUtils.defaultIfBlank(span.provider(), ""));

        // Decimal128(12) as a quoted plain string: toPlainString avoids the exponent notation
        // BigDecimal.toString() produces for small values, which the Decimal parser rejects.
        node.put("total_estimated_cost", cost.toPlainString());
        node.put("total_estimated_cost_version", costVersion);

        var tags = node.putArray("tags");
        Optional.ofNullable(span.tags()).ifPresent(values -> values.forEach(tags::add));

        // Map(String, Int64): sanitizeUsage is the binder's own filter, reused so the two cannot drift.
        var usage = node.putObject("usage");
        UsageUtils.sanitizeUsage(span.usage()).forEach(usage::put);

        // Instant.toString(), as above: best_effort takes the ISO form and ClickHouse truncates to the
        // column's scale -- last_updated_at is DateTime64(6) where start_time / end_time are (9).
        node.put("last_updated_at",
                span.lastUpdatedAt() != null ? span.lastUpdatedAt().toString() : nowForBatch);
        node.put("error_info", span.errorInfo() != null ? JsonUtils.readTree(span.errorInfo()).toString() : "");
        node.put("created_by", userName);
        node.put("last_updated_by", userName);

        // Mirrors bindNanSentinel.
        if (nonNullableColumns) {
            JsonRowValues.putDouble(node, "ttft", nullToNaN(span.ttft()));
        } else if (span.ttft() != null) {
            JsonRowValues.putDouble(node, "ttft", span.ttft());
        } else {
            node.putNull("ttft");
        }

        node.put("environment", StringUtils.defaultString(span.environment()));

        // Omitted rather than null when absent so the column DEFAULT applies directly, instead of
        // depending on input_format_null_as_default the way the binder's bindNull does.
        if (truncationSize > 0) {
            node.put("truncation_threshold", truncationSize);
        }

        if (span.source() != null) {
            node.put("source", span.source().getValue());
        }

        return node;
    }
}

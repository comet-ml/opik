package com.comet.opik.domain.evaluators;

import com.comet.opik.api.FeedbackScoreItem;
import com.comet.opik.api.ScoreSource;
import com.comet.opik.infrastructure.db.JsonEachRowBulkInsert;
import com.comet.opik.infrastructure.db.TraceKeyedTableDeletes;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.WeeklyPartitions;
import com.google.common.base.Preconditions;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.Result;
import io.r2dbc.spi.Statement;
import jakarta.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.stringtemplate.v4.ST;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static com.comet.opik.infrastructure.FilterUtils.getLogComment;
import static com.comet.opik.infrastructure.FilterUtils.getSTWithLogComment;
import static com.comet.opik.utils.AsyncUtils.makeMonoContextAware;
import static com.comet.opik.utils.ValidationUtils.CLICKHOUSE_FIXED_STRING_UUID_FIELD_NULL_VALUE;

/**
 * {@code judge_score_versions}: the score each version of an LLM judge gave. {@code authored_feedback_scores} keeps the
 * latest one, which is what the rest of Opik shows.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class JudgeScoreVersionDAO {

    private static final String TABLE = "judge_score_versions";
    private static final String QUERY_PREFIX = "judge-score-versions";

    /**
     * The versions whose score on a trace belongs to a visible score that is about to be deleted. A judge's scores are
     * stored under whoever logged the trace, so a person's own score can have the same author and name: the visible
     * score's {@code source} tells them apart. {@code FINAL} because the author isn't in the key: when two people run the
     * same version, the row is the last one's.
     */
    private static final String SELECT_VERSIONS_OF_VISIBLE_SCORE = """
            SELECT rule_id, rule_version
            FROM judge_score_versions FINAL
            WHERE workspace_id = :workspace_id
            <if(project_id)>AND project_id = :project_id<endif>
            <if(weeks)>AND toYYYYMMDD(toDate32(id_at) - toIntervalDay(toDayOfWeek(id_at, 1))) IN :weeks<endif>
            AND trace_id = :trace_id
            AND name = :name
            AND author IN (
                SELECT author
                FROM authored_feedback_scores FINAL
                WHERE workspace_id = :workspace_id
                <if(project_id)>AND project_id = :project_id<endif>
                AND entity_type = 'trace'
                AND entity_id = :trace_id
                AND name = :name
                <if(author)>AND author = :author<endif>
                AND source_queue_id = :no_queue
                AND source = :source
            )
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    /** {@code <partition>} is interpolated because {@code IN PARTITION} takes no bound parameter; it is always a long. */
    private static final String DELETE_VERSIONS = """
            DELETE FROM judge_score_versions
            <if(partition)>IN PARTITION <partition><endif>
            WHERE workspace_id = :workspace_id
            <if(project_id)>AND project_id = :project_id<endif>
            AND (rule_id, rule_version) IN arrayZip(:rule_ids, :rule_versions)
            AND trace_id = :trace_id
            AND name = :name
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    private static final String EXISTS_BY_RULE_IDS = """
            SELECT 1 AS found
            FROM judge_score_versions
            WHERE workspace_id = :workspace_id
            AND rule_id IN :rule_ids
            LIMIT 1
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    private static final String DELETE_BY_RULE_IDS = """
            DELETE FROM judge_score_versions
            WHERE workspace_id = :workspace_id
            AND rule_id IN :rule_ids
            SETTINGS log_comment = '<log_comment>'
            ;
            """;

    private record RuleVersion(String ruleId, long version) {
    }

    private final @NonNull ConnectionFactory connectionFactory;
    private final @NonNull JsonEachRowBulkInsert jsonBulkInsert;
    private final @NonNull TraceKeyedTableDeletes deletes;

    public Mono<Long> insert(@NonNull JudgeAnswer answer) {
        var logComment = getLogComment(QUERY_PREFIX + ":insert", answer.workspaceId(), answer.userName(),
                answer.scores().size());
        return jsonBulkInsert.insert(TABLE, logComment, List.<FeedbackScoreItem>copyOf(answer.scores()), score -> {
            var row = JsonUtils.createObjectNode();
            row.put("workspace_id", answer.workspaceId());
            row.put("project_id", answer.projectId().toString());
            row.put("rule_id", answer.ruleId().toString());
            row.put("rule_version", answer.ruleVersion());
            row.put("trace_id", answer.traceId().toString());
            row.put("name", score.name());
            row.put("value", score.value().toPlainString());
            row.put("reason", StringUtils.defaultString(score.reason()));
            row.put("author", answer.userName());
            return row;
        });
    }

    /**
     * The versions behind a trace's visible score, if a judge gave it; workspace from the reactive context. Call it
     * before deleting the visible score, which it reads. It only starts a delete if there are rows, scoped to the
     * trace's week, because the caller waits for it.
     */
    public Mono<Void> deleteByVisibleScore(@NonNull UUID traceId, @NonNull String name, @Nullable String author,
            @Nullable UUID projectId) {
        return makeMonoContextAware((userName, workspaceId) -> {
            var weeks = WeeklyPartitions.weeksOf(List.of(traceId));
            return findVersions(traceId, name, author, projectId, weeks.orElse(null), workspaceId, userName)
                    .filter(CollectionUtils::isNotEmpty)
                    .flatMap(versions -> weeks
                            .map(partitions -> Flux.fromIterable(partitions)
                                    .concatMap(partition -> deleteVersions(versions, traceId, name, projectId,
                                            partition, workspaceId, userName))
                                    .then())
                            .orElseGet(() -> deleteVersions(versions, traceId, name, projectId, null, workspaceId,
                                    userName)));
        });
    }

    private Mono<List<RuleVersion>> findVersions(UUID traceId, String name, String author, UUID projectId,
            List<Long> weeks, String workspaceId, String userName) {
        var template = getSTWithLogComment(SELECT_VERSIONS_OF_VISIBLE_SCORE, QUERY_PREFIX + ":find_by_visible_score",
                workspaceId, userName, "");
        if (projectId != null) {
            template.add("project_id", true);
        }
        if (weeks != null) {
            template.add("weeks", true);
        }
        if (StringUtils.isNotBlank(author)) {
            template.add("author", true);
        }
        return Mono.from(connectionFactory.create())
                .flatMap(connection -> execute(connection, template, statement -> {
                    bindScore(statement, traceId, name, projectId, workspaceId);
                    statement.bind("no_queue", CLICKHOUSE_FIXED_STRING_UUID_FIELD_NULL_VALUE)
                            .bind("source", ScoreSource.ONLINE_SCORING.getValue());
                    if (weeks != null) {
                        statement.bind("weeks", weeks.toArray(Long[]::new));
                    }
                    if (StringUtils.isNotBlank(author)) {
                        statement.bind("author", author);
                    }
                }))
                .flatMap(result -> Flux.from(result.map((row, _) -> new RuleVersion(
                        row.get("rule_id", String.class), row.get("rule_version", Long.class)))).collectList());
    }

    private Mono<Void> deleteVersions(List<RuleVersion> versions, UUID traceId, String name, UUID projectId,
            Long partition, String workspaceId, String userName) {
        var template = getSTWithLogComment(DELETE_VERSIONS, QUERY_PREFIX + ":delete_versions", workspaceId, userName,
                "partition=%s".formatted(partition));
        if (partition != null) {
            template.add("partition", partition);
        }
        if (projectId != null) {
            template.add("project_id", true);
        }
        return Mono.from(connectionFactory.create())
                .flatMap(connection -> execute(connection, template, statement -> {
                    bindScore(statement, traceId, name, projectId, workspaceId);
                    statement.bind("rule_ids", versions.stream().map(RuleVersion::ruleId).toArray(String[]::new))
                            .bind("rule_versions", versions.stream().map(RuleVersion::version).toArray(Long[]::new));
                }))
                .flatMap(result -> Mono.from(result.getRowsUpdated()))
                .then();
    }

    private static void bindScore(Statement statement, UUID traceId, String name, UUID projectId, String workspaceId) {
        statement.bind("workspace_id", workspaceId)
                .bind("trace_id", traceId.toString())
                .bind("name", name);
        if (projectId != null) {
            statement.bind("project_id", projectId.toString());
        }
    }

    /**
     * Judges without judge alignment have no rows here, and this delete can't be scoped to a week, so it visits every
     * part of the table even when nothing matches. It only runs if there are rows.
     */
    public Mono<Void> deleteByRuleIds(@NonNull Set<UUID> ruleIds, @NonNull String workspaceId) {
        Preconditions.checkArgument(CollectionUtils.isNotEmpty(ruleIds), "Argument 'ruleIds' must not be empty");
        var exists = getSTWithLogComment(EXISTS_BY_RULE_IDS, QUERY_PREFIX + ":exists_by_rule_ids", workspaceId, null,
                ruleIds.size());
        var delete = getSTWithLogComment(DELETE_BY_RULE_IDS, QUERY_PREFIX + ":delete_by_rule_ids", workspaceId, null,
                ruleIds.size());
        Consumer<Statement> bindings = statement -> statement
                .bind("workspace_id", workspaceId)
                .bind("rule_ids", ruleIds.stream().map(UUID::toString).toArray(String[]::new));
        return Mono.from(connectionFactory.create())
                .flatMap(connection -> execute(connection, exists, bindings)
                        .flatMap(result -> Mono.from(result.map((row, _) -> row.get("found", Integer.class))))
                        .flatMap(_ -> execute(connection, delete, bindings))
                        .flatMap(result -> Mono.from(result.getRowsUpdated())))
                .then();
    }

    private static Mono<? extends Result> execute(Connection connection, ST template, Consumer<Statement> bindings) {
        var statement = connection.createStatement(template.render());
        bindings.accept(statement);
        return Mono.from(statement.execute());
    }

    /** The trace-delete cascade, for the traces' own rows; workspace from the reactive context. */
    public Mono<Void> deleteByTraceIds(Set<UUID> traceIds, UUID projectId) {
        return deletes.deleteByTraceIds(TABLE, QUERY_PREFIX, traceIds, projectId);
    }

    public Mono<Long> deleteForRetention(List<String> workspaceIds, UUID cutoffId, UUID lowerBound) {
        return deletes.deleteForRetention(TABLE, QUERY_PREFIX, workspaceIds, cutoffId, lowerBound);
    }

    public Mono<Long> deleteForRetentionBounded(Map<String, UUID> workspaceMinIds, UUID cutoffId, UUID lowerBound) {
        return deletes.deleteForRetentionBounded(TABLE, QUERY_PREFIX, workspaceMinIds, cutoffId, lowerBound);
    }
}

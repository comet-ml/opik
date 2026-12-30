package com.comet.opik.domain.evaluators;

import com.comet.opik.api.FeedbackScoreItem;
import com.comet.opik.domain.EntityType;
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

/**
 * {@code judge_score_versions}: the score each version of an LLM judge gave. {@code authored_feedback_scores} keeps the
 * latest one, which is what the rest of Opik shows.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class JudgeScoreVersionDAO {

    private static final String TABLE = "judge_score_versions";
    private static final String QUERY_PREFIX = "judge-score-versions";

    /** {@code <partition>} is interpolated because {@code IN PARTITION} takes no bound parameter; it is always a long. */
    private static final String DELETE_BY_NAME = """
            DELETE FROM judge_score_versions
            <if(partition)>IN PARTITION <partition><endif>
            WHERE workspace_id = :workspace_id
            <if(project_id)>AND project_id = :project_id<endif>
            AND entity_type = :entity_type
            AND entity_id = :entity_id
            AND name = :name
            <if(author)>AND author = :author<endif>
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
            row.put("entity_type", answer.entityType().getType());
            row.put("entity_id", answer.entityId().toString());
            row.put("trace_id", answer.traceId().toString());
            row.put("name", score.name());
            row.put("value", score.value().toPlainString());
            row.put("reason", StringUtils.defaultString(score.reason()));
            row.put("author", answer.userName());
            return row;
        });
    }

    /**
     * Every version's score with that name on a trace; workspace from the reactive context. Scoped to the trace's week:
     * an unscoped delete visits every part of the table, and the caller waits for it.
     */
    public Mono<Void> deleteByName(@NonNull UUID traceId, @NonNull String name, @Nullable String author,
            @Nullable UUID projectId) {
        return makeMonoContextAware((userName, workspaceId) -> WeeklyPartitions.weeksOf(List.of(traceId))
                .map(weeks -> Flux.fromIterable(weeks)
                        .concatMap(week -> deleteByName(traceId, name, author, projectId, week, workspaceId, userName))
                        .then())
                .orElseGet(() -> deleteByName(traceId, name, author, projectId, null, workspaceId, userName)));
    }

    private Mono<Void> deleteByName(UUID traceId, String name, String author, UUID projectId, Long partition,
            String workspaceId, String userName) {
        var template = getSTWithLogComment(DELETE_BY_NAME, QUERY_PREFIX + ":delete_by_name", workspaceId, userName,
                "partition=%s".formatted(partition));
        if (partition != null) {
            template.add("partition", partition);
        }
        if (projectId != null) {
            template.add("project_id", true);
        }
        if (StringUtils.isNotBlank(author)) {
            template.add("author", true);
        }
        return Mono.from(connectionFactory.create())
                .flatMap(connection -> execute(connection, template, statement -> {
                    statement.bind("workspace_id", workspaceId)
                            .bind("entity_type", EntityType.TRACE.getType())
                            .bind("entity_id", traceId.toString())
                            .bind("name", name);
                    if (projectId != null) {
                        statement.bind("project_id", projectId.toString());
                    }
                    if (StringUtils.isNotBlank(author)) {
                        statement.bind("author", author);
                    }
                }))
                .flatMap(result -> Mono.from(result.getRowsUpdated()))
                .then();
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

package com.comet.opik.domain;

import com.comet.opik.api.AssertionResultBatchItem;
import com.comet.opik.api.AssertionStatus;
import com.comet.opik.api.FeedbackScoreItem;
import com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.template.TemplateUtils;
import com.google.common.base.Preconditions;
import com.google.inject.ImplementedBy;
import io.r2dbc.spi.Result;
import io.r2dbc.spi.Statement;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.util.List;

import static com.comet.opik.domain.AsyncContextUtils.bindUserNameAndWorkspace;
import static com.comet.opik.infrastructure.FilterUtils.getLogComment;
import static com.comet.opik.utils.AsyncUtils.makeMonoContextAware;

@ImplementedBy(AssertionResultDAOImpl.class)
public interface AssertionResultDAO {

    Mono<Long> insertBatch(@NonNull EntityType entityType, @NonNull List<? extends FeedbackScoreItem> assertionScores);

    Mono<Long> saveBatch(EntityType entityType, List<AssertionResultBatchItem> assertionResults);
}

@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Slf4j
class AssertionResultDAOImpl implements AssertionResultDAO {

    private static final String BULK_INSERT_ASSERTION_RESULT = """
            INSERT INTO assertion_results(
                entity_type,
                entity_id,
                project_id,
                workspace_id,
                name,
                passed,
                reason,
                source,
                created_by,
                last_updated_by
                <if(internal_scores)>
                , verdict_origin, evaluation_version_id, evaluation_fingerprint, expected_assertions,
                  trial_experiment_id, trial_dataset_item_id, trial_ordinal, trial_runs, trial_pass_threshold
                <endif>
            )
            SETTINGS log_comment = '<log_comment>'
            FORMAT Values
                <items:{item |
                    (
                         :entity_type<item.index>,
                         :entity_id<item.index>,
                         :project_id<item.index>,
                         :workspace_id,
                         :name<item.index>,
                         :status<item.index>,
                         :reason<item.index>,
                         :source<item.index>,
                         :user_name,
                         :user_name
                         <if(internal_scores)>
                         , :verdict_origin<item.index>, :evaluation_version_id<item.index>,
                           :evaluation_fingerprint<item.index>, :expected_assertions<item.index>,
                           :trial_experiment_id<item.index>, :trial_dataset_item_id<item.index>,
                           :trial_ordinal<item.index>, :trial_runs<item.index>, :trial_pass_threshold<item.index>
                         <endif>
                     )
                     <if(item.hasNext)>
                        ,
                     <endif>
                }>
            ;
            """;

    private final @NonNull TransactionTemplateAsync asyncTemplate;

    @Override
    public Mono<Long> insertBatch(@NonNull EntityType entityType,
            @NonNull List<? extends FeedbackScoreItem> assertionScores) {

        Preconditions.checkArgument(CollectionUtils.isNotEmpty(assertionScores),
                "Argument 'assertionScores' must not be empty");

        return asyncTemplate.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {

            var logComment = getLogComment("bulk_insert_assertion_result", workspaceId, userName,
                    assertionScores.size());
            var template = TemplateUtils.getBatchSql(BULK_INSERT_ASSERTION_RESULT, assertionScores.size());
            template.add("log_comment", logComment);
            template.add("internal_scores", true);

            var statement = connection.createStatement(template.render());

            bindParameters(entityType, assertionScores, statement);
            bindUserNameAndWorkspace(statement, userName, workspaceId);

            return Flux.from(statement.execute())
                    .flatMap(Result::getRowsUpdated)
                    .reduce(Long::sum);
        }));
    }

    @Override
    public Mono<Long> saveBatch(@NonNull EntityType entityType,
            @NonNull List<AssertionResultBatchItem> assertionResults) {

        Preconditions.checkArgument(CollectionUtils.isNotEmpty(assertionResults),
                "Argument 'assertionResults' must not be empty");

        return asyncTemplate.nonTransaction(connection -> makeMonoContextAware((userName, workspaceId) -> {

            var logComment = getLogComment("bulk_insert_assertion_result", workspaceId, userName,
                    assertionResults.size());
            var template = TemplateUtils.getBatchSql(BULK_INSERT_ASSERTION_RESULT, assertionResults.size());
            template.add("log_comment", logComment);

            var statement = connection.createStatement(template.render());

            bindAssertionResultParameters(entityType, assertionResults, statement);
            bindUserNameAndWorkspace(statement, userName, workspaceId);

            return Flux.from(statement.execute())
                    .flatMap(Result::getRowsUpdated)
                    .reduce(Long::sum);
        }));
    }

    private void bindParameters(EntityType entityType, List<? extends FeedbackScoreItem> scores,
            Statement statement) {
        for (var i = 0; i < scores.size(); i++) {
            var item = scores.get(i);

            // Same guard as FeedbackScoreDAO, for the other half of the split FeedbackScoreService makes by
            // score destination. No caller can pass a null today — the judge path drops a valueless score
            // before building items and the REST batch endpoints bean-validate value as @NotNull — but the
            // dereference below would raise an NPE that fails the whole insert, taking every other assertion
            // in the batch with it, which is the failure this ticket is about on the feedback-score side.
            Preconditions.checkArgument(item.value() != null,
                    "Assertion score '%s' cannot be stored without a value", item.name());

            statement.bind("entity_type" + i, entityType.getType())
                    .bind("entity_id" + i, item.id())
                    .bind("project_id" + i, item.projectId())
                    .bind("name" + i, item.name())
                    .bind("status" + i, item.value().compareTo(BigDecimal.ONE) >= 0
                            ? AssertionStatus.PASSED.getValue()
                            : AssertionStatus.FAILED.getValue())
                    .bind("source" + i, item.source().getValue())
                    .bind("reason" + i, StringUtils.stripToEmpty(item.reason()));
            var evaluation = item instanceof FeedbackScoreBatchItem batchItem
                    ? batchItem.assertionEvaluation()
                    : null;
            bindEvaluation(statement, i, evaluation);
        }
    }

    private void bindEvaluation(Statement statement, int index, AssertionEvaluation evaluation) {
        var origin = evaluation == null ? AssertionVerdictOrigin.UNKNOWN : evaluation.origin();
        var context = evaluation == null ? null : evaluation.context();
        var trial = context == null ? null : context.trial();
        statement.bind("verdict_origin" + index, origin.getValue())
                .bind("evaluation_version_id" + index, context == null ? "" : context.versionId().toString())
                .bind("evaluation_fingerprint" + index,
                        evaluation == null ? "" : StringUtils.defaultString(evaluation.fingerprint()))
                .bind("expected_assertions" + index,
                        context == null ? "" : JsonUtils.writeValueAsString(context.expectedAssertions()))
                .bind("trial_experiment_id" + index, trial == null ? "" : trial.experimentId().toString())
                .bind("trial_dataset_item_id" + index, trial == null ? "" : trial.datasetItemId().toString())
                .bind("trial_ordinal" + index, trial == null ? -1 : trial.ordinal())
                .bind("trial_runs" + index, trial == null ? 0 : trial.policy().runsPerItem())
                .bind("trial_pass_threshold" + index, trial == null ? 0 : trial.policy().passThreshold());
    }

    private void bindAssertionResultParameters(EntityType entityType, List<AssertionResultBatchItem> items,
            Statement statement) {
        for (var i = 0; i < items.size(); i++) {
            var item = items.get(i);

            statement.bind("entity_type" + i, entityType.getType())
                    .bind("entity_id" + i, item.entityId())
                    .bind("project_id" + i, item.projectId())
                    .bind("name" + i, item.name())
                    .bind("status" + i, item.status().getValue())
                    .bind("source" + i, item.source().getValue())
                    .bind("reason" + i, StringUtils.stripToEmpty(item.reason()));
        }
    }
}

package com.comet.opik.domain.evaluators;

import com.comet.opik.api.LogCriteria;
import com.comet.opik.api.error.ConflictException;
import com.comet.opik.api.error.EntityAlreadyExistsException;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.api.evaluators.AutomationRule;
import com.comet.opik.api.evaluators.AutomationRuleEvaluator;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorSpanLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorSpanUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorType;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdate;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateSpanLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateSpanUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateTraceThreadLlmAsJudge;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateTraceThreadUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUpdateUserDefinedMetricPython;
import com.comet.opik.api.evaluators.AutomationRuleEvaluatorUserDefinedMetricPython;
import com.comet.opik.api.evaluators.EvalTriggerScope;
import com.comet.opik.api.evaluators.ProjectReference;
import com.comet.opik.api.filter.Filter;
import com.comet.opik.api.sorting.AutomationRuleEvaluatorSortingFactory;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.ProjectService;
import com.comet.opik.domain.filter.FilterQueryBuilder;
import com.comet.opik.domain.filter.FilterStrategy;
import com.comet.opik.domain.sorting.SortingQueryBuilder;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.cache.CacheEvict;
import com.comet.opik.infrastructure.cache.Cacheable;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.google.inject.ImplementedBy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.ServerErrorException;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import reactor.core.publisher.Mono;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.sql.SQLIntegrityConstraintViolationException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.comet.opik.api.LogItem.LogPage;
import static com.comet.opik.api.evaluators.AutomationRuleEvaluator.AutomationRuleEvaluatorPage;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;

@ImplementedBy(AutomationRuleEvaluatorServiceImpl.class)
public interface AutomationRuleEvaluatorService {

    <E, F extends Filter, T extends AutomationRuleEvaluator<E, F>> T save(T automationRuleEvaluator,
            @NonNull Set<UUID> projectIds,
            @NonNull String workspaceId, @NonNull String userName);

    void update(@NonNull UUID id, @NonNull Set<UUID> projectIds, @NonNull String workspaceId, @NonNull String userName,
            AutomationRuleEvaluatorUpdate<?, ?> automationRuleEvaluator);

    <E, F extends Filter, T extends AutomationRuleEvaluator<E, F>> T findById(@NonNull UUID id, Set<UUID> projectIds,
            @NonNull String workspaceId);

    <E, F extends Filter, T extends AutomationRuleEvaluator<E, F>> List<T> findByIds(@NonNull Set<UUID> ids,
            Set<UUID> projectIds,
            @NonNull String workspaceId);

    void delete(@NonNull Set<UUID> ids, Set<UUID> projectIds, @NonNull String workspaceId);

    AutomationRuleEvaluatorPage find(int page, int size,
            @NonNull AutomationRuleEvaluatorSearchCriteria searchCriteria,
            @NonNull String workspaceId,
            @NonNull List<String> sortableBy);

    <E, F extends Filter, T extends AutomationRuleEvaluator<E, F>> List<T> findAll(@NonNull UUID projectId,
            @NonNull String workspaceId);

    <E, F extends Filter, T extends AutomationRuleEvaluator<E, F>> List<T> findAll(@NonNull UUID projectId,
            @NonNull String workspaceId, AutomationRuleEvaluatorType type);

    Mono<LogPage> getLogs(LogCriteria criteria);

    void evictCache(String workspaceId);
}

@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
@Slf4j
class AutomationRuleEvaluatorServiceImpl implements AutomationRuleEvaluatorService {

    private static final String EVALUATOR_ALREADY_EXISTS = "AutomationRuleEvaluator already exists";

    private static final Set<AutomationRuleEvaluatorType> LLM_JUDGE_TYPES = Set.of(
            AutomationRuleEvaluatorType.LLM_AS_JUDGE,
            AutomationRuleEvaluatorType.TRACE_THREAD_LLM_AS_JUDGE,
            AutomationRuleEvaluatorType.SPAN_LLM_AS_JUDGE);

    private final @NonNull IdGenerator idGenerator;
    private final @NonNull TransactionTemplate template;
    private final @NonNull AutomationRuleEvaluatorLogsDAO logsDAO;
    private final @NonNull OpikConfiguration opikConfiguration;
    private final @NonNull FilterQueryBuilder filterQueryBuilder;
    private final @NonNull JudgeScoreVersionDAO judgeScoreVersionDAO;
    private final @NonNull AutomationRuleEvaluatorSortingFactory sortingFactory;
    private final @NonNull SortingQueryBuilder sortingQueryBuilder;
    private final @NonNull ProjectService projectService;

    @Override
    @CacheEvict(name = "automation_rule_evaluators_find_all", key = "'*-' + $workspaceId + '-*'", keyUsesPatternMatching = true)
    public <E, F extends Filter, T extends AutomationRuleEvaluator<E, F>> T save(@NonNull T inputRuleEvaluator,
            @NonNull Set<UUID> projectIds, @NonNull String workspaceId, @NonNull String userName) {

        UUID id = idGenerator.generateId();
        IdGenerator.validateVersion(id, "AutomationRuleEvaluator");
        // projectIds are persisted without an existence check, so enforce v7 to avoid storing orphan v4 ids.
        projectIds.forEach(projectId -> idGenerator.validateIdNotInFutureIfPresent(projectId, "project"));

        // Dual-field sync: First projectId becomes the legacy project_id field
        UUID primaryProjectId = projectIds.isEmpty() ? null : projectIds.iterator().next();

        var savedEvaluator = template.inTransaction(WRITE, handle -> {
            var evaluatorsDAO = handle.attach(AutomationRuleEvaluatorDAO.class);
            var projectsDAO = handle.attach(AutomationRuleProjectsDAO.class);
            var ruleDAO = handle.attach(AutomationRuleDAO.class);

            // Auto-suffix the name when it collides with existing rules in the same project(s) (OPIK-7371).
            // Names are not unique at the DB layer, so re-running an SDK script would otherwise create
            // rules that are indistinguishable in the UI.
            String requestedName = inputRuleEvaluator.getName();
            String uniqueName = resolveUniqueName(ruleDAO, requestedName, projectIds, workspaceId, null);

            AutomationRuleEvaluatorModel<?> evaluator = switch (inputRuleEvaluator) {
                case AutomationRuleEvaluatorLlmAsJudge llmAsJudge -> {
                    var definition = llmAsJudge.toBuilder()
                            .id(id)
                            .name(uniqueName)
                            .projectId(primaryProjectId)
                            .createdBy(userName)
                            .lastUpdatedBy(userName)
                            .build();

                    yield AutomationModelEvaluatorMapper.INSTANCE.map(definition);
                }
                case AutomationRuleEvaluatorUserDefinedMetricPython userDefinedMetricPython -> {
                    checkPythonEvaluatorAllowed(userName);
                    var definition = userDefinedMetricPython.toBuilder()
                            .id(id)
                            .name(uniqueName)
                            .projectId(primaryProjectId)
                            .createdBy(userName)
                            .lastUpdatedBy(userName)
                            .build();

                    yield AutomationModelEvaluatorMapper.INSTANCE.map(definition);
                }
                case AutomationRuleEvaluatorTraceThreadLlmAsJudge traceThreadLlmAsJudge -> {
                    var definition = traceThreadLlmAsJudge.toBuilder()
                            .id(id)
                            .name(uniqueName)
                            .projectId(primaryProjectId)
                            .createdBy(userName)
                            .lastUpdatedBy(userName)
                            .build();

                    yield AutomationModelEvaluatorMapper.INSTANCE.map(definition);
                }
                case AutomationRuleEvaluatorTraceThreadUserDefinedMetricPython userDefinedMetricPython -> {
                    checkPythonEvaluatorAllowed(userName);
                    var definition = userDefinedMetricPython.toBuilder()
                            .id(id)
                            .name(uniqueName)
                            .projectId(primaryProjectId)
                            .createdBy(userName)
                            .lastUpdatedBy(userName)
                            .build();

                    yield AutomationModelEvaluatorMapper.INSTANCE.map(definition);
                }
                case AutomationRuleEvaluatorSpanLlmAsJudge spanLlmAsJudge -> {
                    var definition = spanLlmAsJudge.toBuilder()
                            .id(id)
                            .name(uniqueName)
                            .projectId(primaryProjectId)
                            .createdBy(userName)
                            .lastUpdatedBy(userName)
                            .build();

                    yield AutomationModelEvaluatorMapper.INSTANCE.map(definition);
                }
                case AutomationRuleEvaluatorSpanUserDefinedMetricPython spanUserDefinedMetricPython -> {
                    checkPythonEvaluatorAllowed(userName);
                    var definition = spanUserDefinedMetricPython.toBuilder()
                            .id(id)
                            .name(uniqueName)
                            .projectId(primaryProjectId)
                            .createdBy(userName)
                            .lastUpdatedBy(userName)
                            .build();

                    yield AutomationModelEvaluatorMapper.INSTANCE.map(definition);
                }
            };

            if (evaluator.triggerScope() == null) {
                evaluator = evaluator.withTriggerScope(EvalTriggerScope.PRODUCTION);
            }

            try {
                log.debug("Creating {} AutomationRuleEvaluator with id '{}' in projectIds '{}' and workspaceId '{}'",
                        evaluator.type(), id, evaluator.projectIds(), workspaceId);

                evaluatorsDAO.saveBaseRule(evaluator, workspaceId);
                evaluatorsDAO.saveEvaluator(evaluator);
                if (isVersioned(evaluator.type(), workspaceId)) {
                    handle.attach(AutomationRuleEvaluatorVersionDAO.class).saveCurrentVersion(id, workspaceId);
                }

                // Save project associations
                log.debug("Saving {} project associations for rule '{}'", projectIds.size(), id);
                projectsDAO.saveRuleProjects(id, projectIds, workspaceId);

                return evaluator;
            } catch (UnableToExecuteStatementException e) {
                if (e.getCause() instanceof SQLIntegrityConstraintViolationException) {
                    log.info(EVALUATOR_ALREADY_EXISTS, e);
                    throw new EntityAlreadyExistsException(new ErrorMessage(List.of(EVALUATOR_ALREADY_EXISTS)));
                } else {
                    throw e;
                }
            }
        });

        logSuffixApplied(inputRuleEvaluator.getName(), savedEvaluator.name(), workspaceId);

        return findById(savedEvaluator.id(), savedEvaluator.projectIds(), workspaceId);
    }

    /**
     * Resolves a name that is free within the target project(s), appending a {@code -N} suffix on collision
     * (OPIK-7371). Shared by create and update so the suffixing rules cannot drift between them.
     * {@code excludeRuleId} is null on create; on update it is the rule being edited, so it is not treated
     * as colliding with its own current name.
     */
    private String resolveUniqueName(AutomationRuleDAO ruleDAO, String requestedName, Set<UUID> projectIds,
            String workspaceId, UUID excludeRuleId) {
        // Only names sharing the requested prefix are fetched, so the candidate set stays small.
        Set<String> candidates = ruleDAO.findCandidateNames(projectIds, workspaceId,
                AutomationRuleNames.likePrefix(requestedName), excludeRuleId);
        return AutomationRuleNames.generateUniqueName(requestedName, candidates);
    }

    // Logged after the write transaction commits (not inside it) so a rolled-back write never leaves a
    // misleading line behind. Values trail the fixed text so the prefix stays greppable in production.
    private void logSuffixApplied(String requestedName, String appliedName, String workspaceId) {
        if (appliedName != null && !appliedName.equals(requestedName)) {
            log.info("Automation rule name already existed in project scope, stored under a new name: "
                    + "requestedName '{}', appliedName '{}', workspaceId '{}'",
                    requestedName, appliedName, workspaceId);
        }
    }

    @Override
    @CacheEvict(name = "automation_rule_evaluators_find_all", key = "'*-' + $workspaceId + '-*'", keyUsesPatternMatching = true)
    public void update(@NonNull UUID id, @NonNull Set<UUID> projectIds, @NonNull String workspaceId,
            @NonNull String userName, @NonNull AutomationRuleEvaluatorUpdate<?, ?> evaluatorUpdate) {

        projectIds.forEach(projectId -> idGenerator.validateIdNotInFutureIfPresent(projectId, "project"));

        log.debug("Updating AutomationRuleEvaluator with id '{}' in projectIds '{}' and workspaceId '{}'", id,
                projectIds,
                workspaceId);
        String requestedName = evaluatorUpdate.getName();
        String appliedName = template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(AutomationRuleEvaluatorDAO.class);
            var projectsDAO = handle.attach(AutomationRuleProjectsDAO.class);
            var ruleDAO = handle.attach(AutomationRuleDAO.class);
            var versionDAO = handle.attach(AutomationRuleEvaluatorVersionDAO.class);

            try {
                validateTypeUnchanged(dao, id, workspaceId, evaluatorUpdate.getType());

                String filtersJson = AutomationModelEvaluatorMapper.INSTANCE.map(evaluatorUpdate.getFilters());

                // Only resolve a unique name on an actual rename. A non-name edit (sampling rate, enabled,
                // filters) must never rename the rule, even if a same-named rule already exists in the
                // project (e.g. legacy duplicates). This guard stays outside resolveUniqueName because it is
                // specific to update - a create has no current name to compare against (OPIK-7371).
                String currentName = ruleDAO.findNameById(id, workspaceId).orElse(null);
                String uniqueName = Objects.equals(requestedName, currentName)
                        ? requestedName
                        : resolveUniqueName(ruleDAO, requestedName, projectIds, workspaceId, id);

                // Update base rule (project associations handled separately in junction table)
                var triggerScope = evaluatorUpdate.getTriggerScope() != null
                        ? evaluatorUpdate.getTriggerScope()
                        : EvalTriggerScope.PRODUCTION;
                int resultBase = dao.updateBaseRule(id, workspaceId, uniqueName,
                        evaluatorUpdate.getSamplingRate(), evaluatorUpdate.isEnabled(),
                        triggerScope, filtersJson);

                // Update project associations in junction table
                projectsDAO.deleteByRuleIds(Set.of(id), workspaceId);
                projectsDAO.saveRuleProjects(id, projectIds, workspaceId);

                // Clear legacy project_id field to prevent stale data
                dao.clearLegacyProjectId(id, workspaceId);

                AutomationRuleEvaluatorModel<?> modelUpdate = switch (evaluatorUpdate) {
                    case AutomationRuleEvaluatorUpdateLlmAsJudge evaluatorUpdateLlmAsJudge ->
                        LlmAsJudgeAutomationRuleEvaluatorModel.builder()
                                .code(AutomationModelEvaluatorMapper.INSTANCE.map(evaluatorUpdateLlmAsJudge.getCode()))
                                .lastUpdatedBy(userName)
                                .build();
                    case AutomationRuleEvaluatorUpdateUserDefinedMetricPython evaluatorUpdateUserDefinedMetricPython -> {
                        checkPythonEvaluatorAllowed(userName);
                        yield UserDefinedMetricPythonAutomationRuleEvaluatorModel.builder()
                                .code(AutomationModelEvaluatorMapper.INSTANCE
                                        .map(evaluatorUpdateUserDefinedMetricPython.getCode()))
                                .lastUpdatedBy(userName)
                                .build();
                    }
                    case AutomationRuleEvaluatorUpdateTraceThreadLlmAsJudge evaluatorUpdateTraceThreadLlmAsJudge ->
                        TraceThreadLlmAsJudgeAutomationRuleEvaluatorModel.builder()
                                .code(AutomationModelEvaluatorMapper.INSTANCE
                                        .map(evaluatorUpdateTraceThreadLlmAsJudge.getCode()))
                                .lastUpdatedBy(userName)
                                .build();
                    case AutomationRuleEvaluatorUpdateTraceThreadUserDefinedMetricPython evaluatorUpdateTraceThreadUserDefinedMetricPython -> {
                        checkPythonEvaluatorAllowed(userName);
                        yield TraceThreadUserDefinedMetricPythonAutomationRuleEvaluatorModel.builder()
                                .code(AutomationModelEvaluatorMapper.INSTANCE
                                        .map(evaluatorUpdateTraceThreadUserDefinedMetricPython.getCode()))
                                .lastUpdatedBy(userName)
                                .build();
                    }
                    case AutomationRuleEvaluatorUpdateSpanLlmAsJudge evaluatorUpdateSpanLlmAsJudge ->
                        SpanLlmAsJudgeAutomationRuleEvaluatorModel.builder()
                                .code(AutomationModelEvaluatorMapper.INSTANCE
                                        .map(evaluatorUpdateSpanLlmAsJudge.getCode()))
                                .lastUpdatedBy(userName)
                                .build();
                    case AutomationRuleEvaluatorUpdateSpanUserDefinedMetricPython evaluatorUpdateSpanUserDefinedMetricPython -> {
                        checkPythonEvaluatorAllowed(userName);
                        yield SpanUserDefinedMetricPythonAutomationRuleEvaluatorModel.builder()
                                .code(AutomationModelEvaluatorMapper.INSTANCE
                                        .map(evaluatorUpdateSpanUserDefinedMetricPython.getCode()))
                                .lastUpdatedBy(userName)
                                .build();
                    }
                };

                // A judge that has versions keeps getting them without judge alignment. Otherwise its version would
                // stand for two configs once the workspace has judge alignment again.
                boolean isNewVersion = (isVersioned(modelUpdate.type(), workspaceId)
                        || versionDAO.hasVersions(id, workspaceId))
                        && isCodeChanged(dao, id, workspaceId, dao.lockCode(id).orElseThrow(this::newNotFoundException),
                                modelUpdate.code());
                if (isNewVersion) {
                    // The replaced config has no copy if it was saved before the workspace had judge alignment
                    versionDAO.saveCurrentVersion(id, workspaceId);
                }

                int resultEval = dao.updateEvaluator(id, modelUpdate);

                if (resultEval == 0 || resultBase == 0) {
                    throw newNotFoundException();
                }

                if (isNewVersion) {
                    dao.incrementVersion(id);
                    versionDAO.saveCurrentVersion(id, workspaceId);
                }

                return uniqueName;
            } catch (UnableToExecuteStatementException e) {
                if (e.getCause() instanceof SQLIntegrityConstraintViolationException) {
                    log.info(EVALUATOR_ALREADY_EXISTS);
                    throw new EntityAlreadyExistsException(new ErrorMessage(List.of(EVALUATOR_ALREADY_EXISTS)));
                } else {
                    throw e;
                }
            }
        });

        logSuffixApplied(requestedName, appliedName, workspaceId);
    }

    @Override
    public <E, F extends Filter, T extends AutomationRuleEvaluator<E, F>> T findById(@NonNull UUID id,
            Set<UUID> projectIds,
            @NonNull String workspaceId) {
        log.debug("Finding AutomationRuleEvaluator with id '{}' in projectIds '{}' and workspaceId '{}'", id,
                projectIds,
                workspaceId);

        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(AutomationRuleEvaluatorDAO.class);
            var singleIdSet = Collections.singleton(id);
            var criteria = AutomationRuleEvaluatorCriteria.builder().ids(singleIdSet).build();
            List<AutomationRuleEvaluatorModel<?>> models = findRulesWithProjects(dao, workspaceId, projectIds,
                    criteria, null, null, Map.of(), null, null);

            // Enrich models with project names for backward compatibility
            List<AutomationRuleEvaluatorModel<?>> enrichedModels = enrichWithProjectNames(models, workspaceId);

            return enrichedModels.stream()
                    .findFirst()
                    .map(ruleEvaluator -> (AutomationRuleEvaluator<?, ?>) switch (ruleEvaluator) {
                        case LlmAsJudgeAutomationRuleEvaluatorModel llmAsJudge ->
                            AutomationModelEvaluatorMapper.INSTANCE.map(llmAsJudge);
                        case UserDefinedMetricPythonAutomationRuleEvaluatorModel userDefinedMetricPython ->
                            AutomationModelEvaluatorMapper.INSTANCE.map(userDefinedMetricPython);
                        case TraceThreadLlmAsJudgeAutomationRuleEvaluatorModel traceThreadLlmAsJudge ->
                            AutomationModelEvaluatorMapper.INSTANCE.map(traceThreadLlmAsJudge);
                        case TraceThreadUserDefinedMetricPythonAutomationRuleEvaluatorModel traceThreadUserDefinedMetricPython ->
                            AutomationModelEvaluatorMapper.INSTANCE.map(traceThreadUserDefinedMetricPython);
                        case SpanLlmAsJudgeAutomationRuleEvaluatorModel spanLlmAsJudge ->
                            AutomationModelEvaluatorMapper.INSTANCE.map(spanLlmAsJudge);
                        case SpanUserDefinedMetricPythonAutomationRuleEvaluatorModel spanUserDefinedMetricPython ->
                            AutomationModelEvaluatorMapper.INSTANCE.map(spanUserDefinedMetricPython);
                    })
                    .map(evaluator -> (T) evaluator)
                    .orElseThrow(this::newNotFoundException);
        });
    }

    @Override
    public <E, F extends Filter, T extends AutomationRuleEvaluator<E, F>> List<T> findByIds(@NonNull Set<UUID> ids,
            Set<UUID> projectIds,
            @NonNull String workspaceId) {
        log.debug("Finding AutomationRuleEvaluators with ids '{}' in projectIds '{}' and workspaceId '{}'", ids,
                projectIds, workspaceId);

        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(AutomationRuleEvaluatorDAO.class);
            var criteria = AutomationRuleEvaluatorCriteria.builder().ids(ids).build();
            List<AutomationRuleEvaluatorModel<?>> models = findRulesWithProjects(dao, workspaceId, projectIds,
                    criteria, null, null, Map.of(), null, null);

            // Enrich models with project names for backward compatibility
            List<AutomationRuleEvaluatorModel<?>> enrichedModels = enrichWithProjectNames(models, workspaceId);

            return enrichedModels.stream()
                    .map(ruleEvaluator -> (AutomationRuleEvaluator<?, ?>) switch (ruleEvaluator) {
                        case LlmAsJudgeAutomationRuleEvaluatorModel llmAsJudge ->
                            AutomationModelEvaluatorMapper.INSTANCE.map(llmAsJudge);
                        case UserDefinedMetricPythonAutomationRuleEvaluatorModel userDefinedMetricPython ->
                            AutomationModelEvaluatorMapper.INSTANCE.map(userDefinedMetricPython);
                        case TraceThreadLlmAsJudgeAutomationRuleEvaluatorModel traceThreadLlmAsJudge ->
                            AutomationModelEvaluatorMapper.INSTANCE.map(traceThreadLlmAsJudge);
                        case TraceThreadUserDefinedMetricPythonAutomationRuleEvaluatorModel traceThreadUserDefinedMetricPython ->
                            AutomationModelEvaluatorMapper.INSTANCE.map(traceThreadUserDefinedMetricPython);
                        case SpanLlmAsJudgeAutomationRuleEvaluatorModel spanLlmAsJudge ->
                            AutomationModelEvaluatorMapper.INSTANCE.map(spanLlmAsJudge);
                        case SpanUserDefinedMetricPythonAutomationRuleEvaluatorModel spanUserDefinedMetricPython ->
                            AutomationModelEvaluatorMapper.INSTANCE.map(spanUserDefinedMetricPython);
                    })
                    .map(evaluator -> (T) evaluator)
                    .toList();
        });
    }

    @Override
    @CacheEvict(name = "automation_rule_evaluators_find_all", key = "'*-' + $workspaceId + '-*'", keyUsesPatternMatching = true)
    public void delete(@NonNull Set<UUID> ids, Set<UUID> projectIds, @NonNull String workspaceId) {
        if (ids.isEmpty()) {
            log.info("Delete AutomationRuleEvaluator: ids list is empty, returning");
            return;
        }

        log.debug("Deleting AutomationRuleEvaluators with ids {} in projectIds '{}' and workspaceId '{}'", ids,
                projectIds, workspaceId);

        template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(AutomationRuleEvaluatorDAO.class);
            var projectsDAO = handle.attach(AutomationRuleProjectsDAO.class);
            dao.deleteEvaluatorsByIds(workspaceId, ids);
            handle.attach(AutomationRuleEvaluatorVersionDAO.class).deleteByRuleIds(ids, workspaceId);
            projectsDAO.deleteByRuleIds(ids, workspaceId);
            dao.deleteBaseRules(ids, workspaceId, AutomationRule.AutomationRuleAction.EVALUATOR.getAction());
            return null;
        });

        // In the background, because the cached judges are evicted when this method returns and keep scoring until then.
        // The judges are gone by now, so a failure is only logged; the rows left go with their traces.
        judgeScoreVersionDAO.deleteByRuleIds(ids, workspaceId)
                .onErrorResume(error -> {
                    log.error("Failed to delete the score versions of deleted judges, count '{}', workspace '{}'",
                            ids.size(), workspaceId, error);
                    return Mono.empty();
                })
                .subscribe();
    }

    /**
     * A rule keeps its type for life: changing it means deleting the rule and creating a new one.
     */
    private void validateTypeUnchanged(AutomationRuleEvaluatorDAO dao, UUID id, String workspaceId,
            AutomationRuleEvaluatorType requestedType) {
        var currentType = dao.findTypeById(id, workspaceId)
                .map(AutomationRuleEvaluatorType::fromString)
                .orElseThrow(this::newNotFoundException);
        if (currentType != requestedType) {
            throw new ConflictException(
                    "Evaluator type can't be changed, delete the rule and create a new one with the new type, current type '%s', requested type '%s'"
                            .formatted(currentType.getType(), requestedType.getType()));
        }
    }

    /** Only judge alignment uses the versions, so without it a judge doesn't start having them. */
    private boolean isVersioned(AutomationRuleEvaluatorType type, String workspaceId) {
        return LLM_JUDGE_TYPES.contains(type) && opikConfiguration.getJudgeAlignment().isEnabled(workspaceId);
    }

    /**
     * The stored config is read as the new one's type, so a field added since it was stored doesn't count as a change.
     * One that can't be read does, for the new one to replace it.
     */
    private static boolean isCodeChanged(AutomationRuleEvaluatorDAO dao, UUID id, String workspaceId, String storedCode,
            Object newCode) {
        var mapper = AutomationRuleEvaluatorRowMapper.OBJECT_MAPPER;
        try {
            Object stored = mapper.readValue(storedCode, newCode.getClass());
            return !dao.isSameJson(mapper.writeValueAsString(stored), mapper.writeValueAsString(newCode));
        } catch (JsonProcessingException exception) {
            // Only the error's type: its message can quote the prompt
            log.warn("Unreadable stored config of LLM judge, taking it as changed: ruleId '{}', workspaceId '{}', "
                    + "error '{}'", id, workspaceId, exception.getClass().getSimpleName());
            return true;
        }
    }

    private void checkPythonEvaluatorAllowed(String userName) {
        if (!opikConfiguration.getServiceToggles().isPythonEvaluatorAllowed(userName)) {
            throw new ServerErrorException("Python evaluator is disabled", 501);
        }
    }

    private NotFoundException newNotFoundException() {
        String message = "AutomationRuleEvaluator not found";
        log.info(message);
        return new NotFoundException(message,
                Response.status(Response.Status.NOT_FOUND).entity(new ErrorMessage(List.of(message))).build());
    }

    @Override
    public AutomationRuleEvaluatorPage find(int pageNum, int size,
            @NonNull AutomationRuleEvaluatorSearchCriteria searchCriteria,
            @NonNull String workspaceId,
            @NonNull List<String> sortableBy) {

        log.debug("Finding AutomationRuleEvaluators with searchCriteria '{}' in workspaceId '{}'",
                searchCriteria, workspaceId);

        String filtersSQL = Optional.ofNullable(searchCriteria.filters())
                .flatMap(f -> filterQueryBuilder.toAnalyticsDbFilters(f, FilterStrategy.AUTOMATION_RULE_EVALUATOR))
                .orElse(null);

        Map<String, Object> filterMapping = Optional.ofNullable(searchCriteria.filters())
                .map(filterQueryBuilder::toStateSQLMapping)
                .orElse(Map.of());

        String sortingFieldsSql = sortingQueryBuilder.toOrderBySql(
                searchCriteria.sortingFields(),
                sortingFactory.getFieldMapping());

        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(AutomationRuleEvaluatorDAO.class);
            var criteria = AutomationRuleEvaluatorCriteria.builder()
                    .id(searchCriteria.id())
                    .name(searchCriteria.name())
                    .filters(searchCriteria.filters())
                    .build();
            var total = dao.findCount(workspaceId, searchCriteria.projectId(), criteria);
            var offset = (pageNum - 1) * size;

            List<AutomationRuleEvaluatorModel<?>> models = findRulesWithProjects(dao, workspaceId,
                    searchCriteria.projectId(), criteria, sortingFieldsSql, filtersSQL, filterMapping, offset, size);

            // Enrich models with project names for backward compatibility
            List<AutomationRuleEvaluatorModel<?>> enrichedModels = enrichWithProjectNames(models, workspaceId);

            List<AutomationRuleEvaluator<?, ?>> automationRuleEvaluators = List.copyOf(
                    enrichedModels.stream()
                            .map(evaluator -> switch (evaluator) {
                                case LlmAsJudgeAutomationRuleEvaluatorModel llmAsJudge ->
                                    AutomationModelEvaluatorMapper.INSTANCE.map(llmAsJudge);
                                case UserDefinedMetricPythonAutomationRuleEvaluatorModel userDefinedMetricPython ->
                                    AutomationModelEvaluatorMapper.INSTANCE.map(userDefinedMetricPython);
                                case TraceThreadLlmAsJudgeAutomationRuleEvaluatorModel traceThreadLlmAsJudge ->
                                    AutomationModelEvaluatorMapper.INSTANCE.map(traceThreadLlmAsJudge);
                                case TraceThreadUserDefinedMetricPythonAutomationRuleEvaluatorModel traceThreadUserDefinedMetricPython ->
                                    AutomationModelEvaluatorMapper.INSTANCE.map(traceThreadUserDefinedMetricPython);
                                case SpanLlmAsJudgeAutomationRuleEvaluatorModel spanLlmAsJudge ->
                                    AutomationModelEvaluatorMapper.INSTANCE.map(spanLlmAsJudge);
                                case SpanUserDefinedMetricPythonAutomationRuleEvaluatorModel spanUserDefinedMetricPython ->
                                    AutomationModelEvaluatorMapper.INSTANCE.map(spanUserDefinedMetricPython);
                            })
                            .toList());

            log.info("Found {} AutomationRuleEvaluators for searchCriteria '{}'", automationRuleEvaluators.size(),
                    searchCriteria);
            return AutomationRuleEvaluatorPage.builder()
                    .page(pageNum)
                    .size(automationRuleEvaluators.size())
                    .total(total)
                    .content(automationRuleEvaluators)
                    .sortableBy(sortableBy)
                    .build();
        });
    }

    /**
     * Find all automation rule evaluators for a project.
     * <p>
     * <strong>WARNING:</strong> Do NOT add {@code @Cacheable} annotation to this method.
     * This method delegates to the 3-parameter {@link #findAll(UUID, String, AutomationRuleEvaluatorType)}
     * which already has caching. Adding {@code @Cacheable} here would create nested cache operations
     * that cause nested {@code Mono.block()} calls, leading to reactor threading violations and
     * Redis timeout exceptions.
     * </p>
     *
     * @param projectId the project ID
     * @param workspaceId the workspace ID
     * @param <E> the entity type
     * @param <F> the filter type
     * @param <T> the automation rule evaluator type
     * @return list of automation rule evaluators
     */
    @Override
    public <E, F extends Filter, T extends AutomationRuleEvaluator<E, F>> List<T> findAll(
            @NonNull UUID projectId, @NonNull String workspaceId) {
        return findAll(projectId, workspaceId, null);
    }

    @Override
    @Cacheable(name = "automation_rule_evaluators_find_all", key = "$projectId + '-' + $workspaceId + '-' + ($type != null ? $type : 'all')", returnType = AutomationRuleEvaluator.class, wrapperType = List.class)
    public <E, F extends Filter, T extends AutomationRuleEvaluator<E, F>> List<T> findAll(
            @NonNull UUID projectId, @NonNull String workspaceId, AutomationRuleEvaluatorType type) {
        log.info("Finding AutomationRuleEvaluators, projectId '{}', workspaceId '{}', type '{}'", projectId,
                workspaceId, type);
        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(AutomationRuleEvaluatorDAO.class);
            var criteria = AutomationRuleEvaluatorCriteria.builder().type(type).build();
            var results = findRulesWithProjects(dao, workspaceId, projectId, criteria);
            log.debug("Found {} evaluators for projectId '{}', workspaceId '{}', type '{}'",
                    results.size(), projectId, workspaceId, type);

            // Enrich models with project names for backward compatibility
            List<AutomationRuleEvaluatorModel<?>> enrichedModels = enrichWithProjectNames(results, workspaceId);

            return enrichedModels
                    .stream()
                    .map(evaluator -> switch (evaluator) {
                        case LlmAsJudgeAutomationRuleEvaluatorModel llmAsJudge ->
                            (T) AutomationModelEvaluatorMapper.INSTANCE.map(llmAsJudge);
                        case UserDefinedMetricPythonAutomationRuleEvaluatorModel userDefinedMetricPython ->
                            (T) AutomationModelEvaluatorMapper.INSTANCE.map(userDefinedMetricPython);
                        case TraceThreadLlmAsJudgeAutomationRuleEvaluatorModel traceThreadLlmAsJudge ->
                            (T) AutomationModelEvaluatorMapper.INSTANCE.map(traceThreadLlmAsJudge);
                        case TraceThreadUserDefinedMetricPythonAutomationRuleEvaluatorModel traceThreadUserDefinedMetricPython ->
                            (T) AutomationModelEvaluatorMapper.INSTANCE.map(traceThreadUserDefinedMetricPython);
                        case SpanLlmAsJudgeAutomationRuleEvaluatorModel spanLlmAsJudge ->
                            (T) AutomationModelEvaluatorMapper.INSTANCE.map(spanLlmAsJudge);
                        case SpanUserDefinedMetricPythonAutomationRuleEvaluatorModel spanUserDefinedMetricPython ->
                            (T) AutomationModelEvaluatorMapper.INSTANCE.map(spanUserDefinedMetricPython);
                    })
                    .toList();
        });
    }

    @Override
    public Mono<LogPage> getLogs(@NonNull LogCriteria criteria) {
        return logsDAO.findLogs(criteria)
                .collectList()
                .map(logs -> LogPage.builder()
                        .content(logs)
                        .page(Optional.ofNullable(criteria.page()).orElse(1))
                        .total(logs.size())
                        .size(logs.size())
                        .build());
    }

    private List<AutomationRuleEvaluatorModel<?>> findRulesWithProjects(
            AutomationRuleEvaluatorDAO dao,
            String workspaceId,
            Set<UUID> projectIds,
            AutomationRuleEvaluatorCriteria criteria,
            String sortingFields,
            String filters,
            Map<String, Object> filterMapping,
            Integer offset,
            Integer limit) {

        // Query 1: Get paginated rules without project data (no duplication)
        var rules = dao.findRulesWithoutProjects(workspaceId, projectIds, criteria.action(), criteria.type(),
                criteria.ids(), criteria.id(), criteria.name(), sortingFields, filters, filterMapping, offset, limit);

        if (rules.isEmpty()) {
            return List.of();
        }

        // Query 2: Bulk fetch project associations for these rules
        var ruleIds = rules.stream().map(AutomationRuleEvaluatorModel::id).toList();
        var projectMappings = dao.findProjectMappings(ruleIds, workspaceId);

        // Merge project IDs into rules with legacy fallback (business logic)
        return rules.stream()
                .<AutomationRuleEvaluatorModel<?>>map(rule -> {
                    var projectsFromJunction = projectMappings.getOrDefault(rule.id(), Set.of());

                    // Legacy fallback: If junction table is empty but rule has legacy project_id,
                    // keep the legacy value (set by row mapper)
                    if (projectsFromJunction.isEmpty() && !rule.projectIds().isEmpty()) {
                        // Rule was created before multi-project support, use legacy value
                        return rule;
                    }

                    // Use junction table data (new/updated rules)
                    return rule.withProjectIds(projectsFromJunction);
                })
                .toList();
    }

    private List<AutomationRuleEvaluatorModel<?>> findRulesWithProjects(
            AutomationRuleEvaluatorDAO dao,
            String workspaceId,
            UUID projectId,
            AutomationRuleEvaluatorCriteria criteria,
            String sortingFields,
            String filters,
            Map<String, Object> filterMapping,
            Integer offset,
            Integer limit) {
        // Backward compatibility: convert single projectId to set
        return findRulesWithProjects(dao, workspaceId,
                Optional.ofNullable(projectId).map(Set::of).orElse(null),
                criteria, sortingFields, filters, filterMapping, offset, limit);
    }

    private List<AutomationRuleEvaluatorModel<?>> findRulesWithProjects(
            AutomationRuleEvaluatorDAO dao,
            String workspaceId,
            UUID projectId,
            AutomationRuleEvaluatorCriteria criteria) {
        return findRulesWithProjects(dao, workspaceId, projectId, criteria, null, null, Map.of(), null, null);
    }

    /**
     * Enriches a list of AutomationRuleEvaluatorModel with project names resolved from their projectId.
     * This supports backwards compatibility by populating the legacy projectName field.
     *
     * @param models the models to enrich
     * @param workspaceId the workspace ID for fetching projects
     * @return the enriched models with projectName populated
     */
    private List<AutomationRuleEvaluatorModel<?>> enrichWithProjectNames(
            List<AutomationRuleEvaluatorModel<?>> models,
            String workspaceId) {

        if (models.isEmpty()) {
            return models;
        }

        // Log incoming models for debugging
        models.forEach(model -> log.debug(
                "Model before enrichment - id: '{}', projectId: '{}', projectIds: '{}'",
                model.id(), model.projectId(), model.projectIds()));

        // Extract unique project IDs from all models' projectIds sets
        Set<UUID> allProjectIds = models.stream()
                .flatMap(model -> model.projectIds().stream())
                .collect(java.util.stream.Collectors.toSet());

        if (allProjectIds.isEmpty()) {
            return models;
        }

        // Use ProjectService to fetch project names (ensures consistent logic and forward compatibility)
        Map<UUID, String> projectNameMap = projectService.findIdToNameByIds(workspaceId, allProjectIds);

        // Log enrichment details
        log.debug("Fetched '{}' project names for '{}' project IDs", projectNameMap.size(), allProjectIds.size());

        // Enrich each model with its project name
        List<AutomationRuleEvaluatorModel<?>> enrichedModels = models.stream()
                .<AutomationRuleEvaluatorModel<?>>map(model -> enrichModelWithProjectName(model, projectNameMap))
                .toList();

        // Log enriched models for debugging
        enrichedModels.forEach(model -> log.debug("Model after enrichment - id: '{}', projectId: '{}'",
                model.id(), model.projectId()));

        return enrichedModels;
    }

    /**
     * Enriches a single AutomationRuleEvaluatorModel with project references.
     *
     * @param model the model to enrich
     * @param projectNameMap map of projectId to projectName
     * @return the enriched model
     */
    private AutomationRuleEvaluatorModel<?> enrichModelWithProjectName(
            AutomationRuleEvaluatorModel<?> model,
            Map<UUID, String> projectNameMap) {

        if (model.projectIds().isEmpty()) {
            log.debug("Skipping enrichment for rule '{}' - no projects assigned", model.id());
            return model;
        }

        // Build SortedSet of ProjectReference objects (unique, sorted alphabetically by name)
        SortedSet<ProjectReference> projects = model.projectIds().stream()
                .map(id -> {
                    String name = projectNameMap.get(id);
                    if (name == null) {
                        log.warn("Project name not found for projectId '{}' in rule '{}'", id, model.id());
                        return null;
                    }
                    return new ProjectReference(id, name);
                })
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(TreeSet::new));

        log.debug("Enriched rule '{}' with {} projects", model.id(), projects.size());

        // For backward compatibility: derive legacy fields from first project
        UUID projectId = projects.isEmpty() ? null : projects.first().projectId();
        String projectName = projects.isEmpty() ? null : projects.first().projectName();

        // Use polymorphic method to update the model with projects and legacy fields
        return model.withProjectDetails(projectId, projectName, projects);
    }

    @Override
    @CacheEvict(name = "automation_rule_evaluators_find_all", key = "'*-' + $workspaceId + '-*'", keyUsesPatternMatching = true)
    public void evictCache(@NonNull String workspaceId) {
        log.debug("Evicted automation rule cache for workspace, workspaceId='{}'", workspaceId);
    }
}

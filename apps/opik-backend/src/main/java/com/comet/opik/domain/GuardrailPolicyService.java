package com.comet.opik.domain;

import com.comet.opik.api.GuardrailExecutionScope;
import com.comet.opik.api.GuardrailPolicy;
import com.comet.opik.api.GuardrailPolicy.GuardrailPolicyPage;
import com.comet.opik.api.GuardrailPolicyRule;
import com.comet.opik.api.GuardrailType;
import com.comet.opik.api.error.EntityAlreadyExistsException;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.api.sorting.SortingFactoryGuardrailPolicies;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.sorting.SortingQueryBuilder;
import com.comet.opik.infrastructure.FeatureFlags;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.inject.ImplementedBy;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import lombok.Builder;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.sql.SQLIntegrityConstraintViolationException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;

@ImplementedBy(GuardrailPolicyServiceImpl.class)
public interface GuardrailPolicyService {

    UUID create(GuardrailPolicy policy);

    GuardrailPolicy findById(UUID id);

    GuardrailPolicyPage find(int page, int size, String name, Set<String> names,
            GuardrailExecutionScope executionScope, List<SortingField> sortingFields);

    void update(UUID id, GuardrailPolicy policy);

    void delete(UUID id);

    /** As {@link #delete(UUID)}, for several; ids the workspace does not have are skipped. */
    void delete(Set<UUID> ids);
}

@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class GuardrailPolicyServiceImpl implements GuardrailPolicyService {

    private static final Set<GuardrailType> SUPPORTED_TYPES = EnumSet.of(GuardrailType.PII, GuardrailType.TOPIC,
            GuardrailType.PROMPT_INJECTION, GuardrailType.CUSTOM_CLASSIFIER);
    private static final String POLICY_NOT_FOUND = "Guardrail policy not found";
    private static final String POLICY_ALREADY_EXISTS = "Guardrail policy already exists";

    private final @NonNull TransactionTemplate template;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull SortingFactoryGuardrailPolicies sortingFactory;
    private final @NonNull SortingQueryBuilder sortingQueryBuilder;
    private final @NonNull FeatureFlags featureFlags;

    @Override
    public UUID create(@NonNull GuardrailPolicy policy) {
        var valid = withValidRules(policy);
        requireFineTuning(valid);
        var newPolicy = valid.policy().toBuilder()
                .id(policy.id() == null ? idGenerator.generateId() : policy.id())
                .build();
        IdGenerator.validateVersion(newPolicy.id(), "guardrail policy");
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        template.inTransaction(WRITE, handle -> {
            requireUsableModels(handle, valid.modelIdsByRuleIndex(), workspaceId);
            var dao = handle.attach(GuardrailPolicyDAO.class);
            try {
                dao.save(newPolicy, workspaceId, userName);
            } catch (UnableToExecuteStatementException exception) {
                throw conflictOr(exception);
            }
            saveRules(dao, newPolicy, userName);
            return null;
        });
        log.info("Created guardrail policy with id '{}', name '{}' in workspace '{}'", newPolicy.id(),
                newPolicy.name(), workspaceId);
        return newPolicy.id();
    }

    @Override
    public GuardrailPolicy findById(@NonNull UUID id) {
        String workspaceId = requestContext.get().getWorkspaceId();

        return template.inTransaction(READ_ONLY, handle -> handle.attach(GuardrailPolicyDAO.class)
                .findById(id, workspaceId)
                .orElseThrow(() -> new NotFoundException(POLICY_NOT_FOUND)));
    }

    @Override
    public GuardrailPolicyPage find(int page, int size, String name, @NonNull Set<String> names,
            GuardrailExecutionScope executionScope, @NonNull List<SortingField> sortingFields) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String nameTerm = Optional.ofNullable(StringUtils.trimToNull(name))
                .map(GuardrailPolicyDAO::escapeLike)
                .orElse(null);
        String sortingFieldsSql = sortingQueryBuilder.toOrderBySql(sortingFields);

        return template.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(GuardrailPolicyDAO.class);
            long total = dao.count(workspaceId, nameTerm, names, executionScope);
            var pageIds = dao.findPageIds(workspaceId, nameTerm, names, executionScope, sortingFieldsSql, size,
                    (page - 1) * size);
            Map<UUID, GuardrailPolicy> byId = pageIds.isEmpty()
                    ? Map.of()
                    : dao.findByIds(pageIds, workspaceId).stream()
                            .collect(Collectors.toMap(GuardrailPolicy::id, Function.identity()));
            var policies = pageIds.stream().map(byId::get).toList();
            return GuardrailPolicyPage.builder()
                    .content(policies)
                    .page(page)
                    .size(policies.size())
                    .total(total)
                    .sortableBy(sortingFactory.getSortableFields())
                    .build();
        });
    }

    @Override
    public void update(@NonNull UUID id, @NonNull GuardrailPolicy policy) {
        var valid = withValidRules(policy);
        requireFineTuning(valid);
        var updatedPolicy = valid.policy().toBuilder().id(id).build();
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        template.inTransaction(WRITE, handle -> {
            requireUsableModels(handle, valid.modelIdsByRuleIndex(), workspaceId);
            var dao = handle.attach(GuardrailPolicyDAO.class);
            int updated;
            try {
                updated = dao.update(updatedPolicy, workspaceId, userName);
            } catch (UnableToExecuteStatementException exception) {
                throw conflictOr(exception);
            }
            if (updated == 0) {
                throw new NotFoundException(POLICY_NOT_FOUND);
            }
            dao.deleteRules(List.of(id));
            saveRules(dao, updatedPolicy, userName);
            return null;
        });
        log.info("Updated guardrail policy with id '{}' in workspace '{}'", id, workspaceId);
    }

    @Override
    public void delete(@NonNull UUID id) {
        String workspaceId = requestContext.get().getWorkspaceId();

        template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(GuardrailPolicyDAO.class);
            // Rules carry no workspace, so they go only once this workspace's policy is gone.
            if (dao.delete(id, workspaceId) > 0) {
                dao.deleteRules(List.of(id));
            }
            return null;
        });
        log.info("Deleted guardrail policy with id '{}' in workspace '{}'", id, workspaceId);
    }

    @Override
    public void delete(@NonNull Set<UUID> ids) {
        String workspaceId = requestContext.get().getWorkspaceId();

        int deleted = template.inTransaction(WRITE, handle -> {
            var dao = handle.attach(GuardrailPolicyDAO.class);
            // Only this workspace's: rules carry no workspace, so another's policy keeps its rules.
            var found = dao.findIds(ids, workspaceId);
            if (found.isEmpty()) {
                return 0;
            }
            int count = dao.deleteAll(found, workspaceId);
            dao.deleteRules(found);
            return count;
        });
        log.info("Deleted guardrail policies in workspace '{}', count '{}'", workspaceId, deleted);
    }

    /** A rule naming a model is fine-tuning, which the deployment has on or off, as for the models API. */
    private void requireFineTuning(ValidPolicy valid) {
        if (!valid.modelIdsByRuleIndex().isEmpty()) {
            featureFlags.checkGuardrailsFineTuningEnabled();
        }
    }

    /**
     * A rule names a fine-tuned model only when the model is the workspace's and has a serving run, the rule of
     * {@link GuardrailModelRules}. Checked under the model row's lock, which the model's delete takes too: a rule
     * committed between the delete's own check and the model's delete would otherwise name a deleted model. Taken
     * before the policy is written, so the lock order is always model, then policy.
     *
     * @param modelIdsByRuleIndex the model each custom classifier rule names, by the rule's index
     */
    private static void requireUsableModels(Handle handle, Map<Integer, UUID> modelIdsByRuleIndex,
            String workspaceId) {
        var models = handle.attach(GuardrailModelDAO.class);
        modelIdsByRuleIndex.forEach((index, modelId) -> {
            var path = "rules[%d].config.%s".formatted(index, GuardrailQuestions.MODEL_ID);
            if (models.lock(modelId, workspaceId).isEmpty()) {
                throw GuardrailModelRules.notFound(path);
            }
            var model = models.findById(modelId, workspaceId).orElseThrow();
            GuardrailModelRules.requireServingRun(model.servingRunId(), path);
        });
    }

    private void saveRules(GuardrailPolicyDAO dao, GuardrailPolicy policy, String userName) {
        var rules = policy.rules();
        dao.saveRules(rules.stream().map(rule -> idGenerator.generateId()).toList(), policy.id(),
                rules.stream().map(GuardrailPolicyRule::type).toList(),
                rules.stream().map(GuardrailPolicyRule::config).toList(), userName);
    }

    private static RuntimeException conflictOr(UnableToExecuteStatementException exception) {
        if (exception.getCause() instanceof SQLIntegrityConstraintViolationException) {
            return new EntityAlreadyExistsException(new ErrorMessage(List.of(POLICY_ALREADY_EXISTS)));
        }
        return exception;
    }

    /** A policy with its rules checked and normalized, and the model each custom classifier rule names, by index. */
    @Builder(toBuilder = true)
    private record ValidPolicy(GuardrailPolicy policy, Map<Integer, UUID> modelIdsByRuleIndex) {
    }

    /** Checks every rule and keeps only the settings its type uses, so stored configs hold nothing else. */
    private static ValidPolicy withValidRules(GuardrailPolicy policy) {
        var types = EnumSet.noneOf(GuardrailType.class);
        var rules = new ArrayList<GuardrailPolicyRule>(policy.rules().size());
        var modelIdsByRuleIndex = new LinkedHashMap<Integer, UUID>();
        for (int index = 0; index < policy.rules().size(); index++) {
            var rule = policy.rules().get(index);
            if (!types.add(rule.type())) {
                throw new BadRequestException(
                        "rules[%d].type '%s' is repeated: a policy holds at most one rule per type"
                                .formatted(index, rule.type()));
            }
            var config = config(index, rule);
            if (config.has(GuardrailQuestions.MODEL_ID)) {
                modelIdsByRuleIndex.put(index, UUID.fromString(config.get(GuardrailQuestions.MODEL_ID).asText()));
            }
            rules.add(rule.toBuilder().config(config).build());
        }
        return ValidPolicy.builder()
                .policy(policy.toBuilder()
                        .executionScope(
                                Optional.ofNullable(policy.executionScope()).orElse(GuardrailExecutionScope.ON_REQUEST))
                        .rules(rules)
                        .build())
                .modelIdsByRuleIndex(modelIdsByRuleIndex)
                .build();
    }

    private static JsonNode config(int index, GuardrailPolicyRule rule) {
        if (!SUPPORTED_TYPES.contains(rule.type())) {
            throw new BadRequestException("rules[%d].type '%s' is not supported".formatted(index, rule.type()));
        }
        var config = rule.config();
        if (!config.isObject()) {
            throw new BadRequestException("rules[%d].config must be an object".formatted(index));
        }
        if (config.has("threshold")) {
            throw new BadRequestException(
                    "rules[%d].config.threshold is not accepted: thresholds are set by the server".formatted(index));
        }
        // The same checks as the validations API, so a policy that can be saved is one the checks accept.
        var path = "rules[%d].config".formatted(index);
        var normalized = JsonUtils.createObjectNode();
        if (rule.type() == GuardrailType.PII) {
            GuardrailQuestions.piiEntities(path, config).forEach(normalized.putArray("entities")::add);
        } else if (rule.type() == GuardrailType.TOPIC) {
            var topics = GuardrailQuestions.topicLists(path, config);
            if (!topics.allowed().isEmpty()) {
                topics.allowed().forEach(normalized.putArray(GuardrailQuestions.ALLOWED_TOPICS)::add);
            }
            if (!topics.restricted().isEmpty()) {
                topics.restricted().forEach(normalized.putArray(GuardrailQuestions.RESTRICTED_TOPICS)::add);
            }
        } else if (rule.type() == GuardrailType.CUSTOM_CLASSIFIER) {
            // A prompt is the whole check; a model is checked against the workspace's models in the transaction.
            var classifier = GuardrailQuestions.customClassifier(path, config);
            if (classifier.isModel()) {
                normalized.put(GuardrailQuestions.MODEL_ID, classifier.modelId().toString());
            } else {
                normalized.put(GuardrailQuestions.PROMPT, classifier.prompt());
            }
        }
        return normalized;
    }
}

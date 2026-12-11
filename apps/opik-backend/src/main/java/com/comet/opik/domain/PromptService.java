package com.comet.opik.domain;

import com.comet.opik.api.CreatePromptVersion;
import com.comet.opik.api.Prompt;
import com.comet.opik.api.PromptType;
import com.comet.opik.api.PromptVersion;
import com.comet.opik.api.PromptVersion.PromptVersionPage;
import com.comet.opik.api.PromptVersionBatchUpdate;
import com.comet.opik.api.PromptVersionLink;
import com.comet.opik.api.PromptVersionType;
import com.comet.opik.api.TemplateStructure;
import com.comet.opik.api.error.ConflictException;
import com.comet.opik.api.error.EntityAlreadyExistsException;
import com.comet.opik.api.events.webhooks.AlertEvent;
import com.comet.opik.api.filter.Filter;
import com.comet.opik.api.sorting.SortingFactoryPromptVersions;
import com.comet.opik.api.sorting.SortingFactoryPrompts;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.filter.FilterQueryBuilder;
import com.comet.opik.domain.filter.FilterStrategy;
import com.comet.opik.domain.sorting.SortingQueryBuilder;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.bi.AnalyticsService;
import com.comet.opik.infrastructure.lock.LockService;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.Offload;
import com.comet.opik.utils.TemplateParseUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.eventbus.EventBus;
import com.google.inject.ImplementedBy;
import io.dropwizard.jersey.errors.ErrorMessage;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Function;

import static com.comet.opik.api.AlertEventType.PROMPT_COMMITTED;
import static com.comet.opik.api.AlertEventType.PROMPT_CREATED;
import static com.comet.opik.api.AlertEventType.PROMPT_DELETED;
import static com.comet.opik.api.Prompt.PromptPage;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static com.comet.opik.utils.AsyncUtils.makeMonoContextAware;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;

@ImplementedBy(PromptServiceImpl.class)
public interface PromptService {
    Mono<Prompt> create(Prompt promptRequest);

    PromptPage find(String name, UUID projectId, int page, int size, List<SortingField> sortingFields,
            List<? extends Filter> filters);

    Mono<PromptVersion> createPromptVersion(CreatePromptVersion promptVersion);

    void update(@NonNull UUID id, Prompt prompt);

    void delete(UUID id);

    void delete(Set<UUID> ids);

    Prompt getById(UUID id);

    Prompt getById(UUID id, UUID maskId);

    Prompt getById(UUID id, UUID maskId, String environment);

    Mono<Void> setVersionEnvironment(UUID versionId, Set<String> environments);

    List<Prompt> getByIds(Set<UUID> ids);

    List<PromptVersion> retrieveVersionsByIds(List<UUID> ids);

    PromptVersionPage getVersionsByPromptId(
            UUID promptId,
            String search,
            int page,
            int size,
            List<SortingField> sortingFields,
            List<? extends Filter> filters);

    PromptVersion getVersionById(UUID id);

    PromptVersion getVersionByNumber(UUID promptId, String versionNumber);

    int updateVersions(PromptVersionBatchUpdate update);

    Mono<Map<UUID, PromptVersion>> findVersionByIds(Set<UUID> ids);

    PromptVersion retrievePromptVersion(String name, String commit, String environment, String versionNumber,
            String projectName);

    Mono<PromptVersion> restorePromptVersion(UUID promptId, UUID versionId);

    Mono<Map<UUID, PromptVersionInfo>> getVersionsInfoByVersionsIds(Set<UUID> versionsIds);

    List<PromptVersionLink> getByCommits(List<String> commits);

    Prompt getByCommit(String commit);
}

@Singleton
@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
class PromptServiceImpl implements PromptService {

    private static final String ALREADY_EXISTS = "Prompt id or name already exists";
    private static final String VERSION_ALREADY_EXISTS = "Prompt version already exists";
    private static final String BI_EVENT_PROMPT_VERSION_CREATED = "prompt_version_created";
    private static final String PROMPT_NOT_FOUND = "Prompt not found";
    private static final String PROMPT_VERSION_NOT_FOUND = "Prompt version not found";
    private static final String PROMPT_VERSION_LOCK = "prompt_version:%s:%s";
    private static final String MASK_ENV_NOT_ALLOWED = "environment cannot be set on a mask version";
    private static final String ENV_MASK_MUTUALLY_EXCLUSIVE = "environment and mask_id are mutually exclusive";

    /**
     * Compares metadata values the way the SDKs' checks do: 1 and 1.0 are the same value, while
     * {@link JsonNode#equals(Object)} also compares the number's type.
     */
    private static final Comparator<JsonNode> METADATA_VALUE_COMPARATOR = (a, b) -> a.isNumber() && b.isNumber()
            ? a.decimalValue().compareTo(b.decimalValue())
            : a.equals(b) ? 0 : 1;

    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull TransactionTemplate transactionTemplate;
    private final @NonNull SortingQueryBuilder sortingQueryBuilder;
    private final @NonNull FilterQueryBuilder filterQueryBuilder;
    private final @NonNull SortingFactoryPrompts sortingFactory;
    private final @NonNull SortingFactoryPromptVersions sortingFactoryPromptVersions;
    private final @NonNull EventBus eventBus;
    private final @NonNull ProjectService projectService;
    private final @NonNull EnvironmentService environmentService;
    private final @NonNull LockService lockService;
    private final @NonNull AnalyticsService analyticsService;

    @Override
    public Mono<Prompt> create(@NonNull Prompt promptRequest) {

        String workspaceId = requestContext.get().getWorkspaceId();
        String workspaceName = requestContext.get().getWorkspaceName();
        String userName = requestContext.get().getUserName();

        return Offload.blocking(() -> resolveProjectAndBuildPrompt(promptRequest, workspaceId, userName))
                .flatMap(newPrompt -> Offload.blocking(() -> saveNewPrompt(workspaceId, newPrompt))
                        .flatMap(createdPrompt -> createPromptVersionFromPromptRequest(createdPrompt, workspaceId,
                                promptRequest)
                                .thenReturn(createdPrompt))
                        .doOnNext(createdPrompt -> eventBus.post(AlertEvent.builder()
                                .eventType(PROMPT_CREATED)
                                .userName(userName)
                                .workspaceId(workspaceId)
                                .workspaceName(workspaceName)
                                .projectId(newPrompt.projectId())
                                .payload(newPrompt)
                                .build())));
    }

    private Prompt resolveProjectAndBuildPrompt(Prompt promptRequest, String workspaceId, String userName) {
        var builder = promptRequest.toBuilder()
                .id(promptRequest.id() == null ? idGenerator.generateId() : promptRequest.id())
                .createdBy(userName)
                .lastUpdatedBy(userName);

        if (promptRequest.projectId() == null) {
            var projectName = StringUtils.defaultIfBlank(promptRequest.projectName(), ProjectService.DEFAULT_PROJECT);
            builder.projectId(projectService.getOrCreate(workspaceId, projectName, userName).id());
        }

        var newPrompt = builder.build();

        projectService.validateProjectIdExists(newPrompt.projectId(), workspaceId);

        return newPrompt;
    }

    private Prompt saveNewPrompt(String workspaceId, Prompt newPrompt) {
        Prompt createdPrompt = EntityConstraintHandler
                .handle(() -> savePrompt(workspaceId, newPrompt))
                .withError(this::newPromptConflict);

        log.info("Prompt created with id '{}' name '{}', on workspace_id '{}'", createdPrompt.id(),
                createdPrompt.name(),
                workspaceId);

        return createdPrompt;
    }

    private Mono<PromptVersion> createPromptVersionFromPromptRequest(Prompt createdPrompt,
            String workspaceId,
            Prompt promptRequest) {
        if (StringUtils.isEmpty(promptRequest.template())) {
            return Mono.empty();
        }

        // Each attempt mints a new version id under the lock, so a constraint violation is retried with a new one
        return promptVersionLock(workspaceId, createdPrompt.id(), () -> EntityConstraintHandler
                .handle(() -> {
                    UUID versionId = idGenerator.generateId();
                    PromptVersion promptVersion = PromptVersion.builder()
                            .id(versionId)
                            .promptId(createdPrompt.id())
                            .commit(CommitUtils.getCommit(versionId))
                            .template(promptRequest.template())
                            .metadata(promptRequest.metadata())
                            .changeDescription(promptRequest.changeDescription())
                            .type(promptRequest.type())
                            .createdBy(createdPrompt.createdBy())
                            .build();

                    return savePromptVersion(workspaceId, createdPrompt.projectId(), promptVersion,
                            createdPrompt.name());
                })
                .withRetry(3, this::newVersionConflict));
    }

    private Prompt savePrompt(String workspaceId, Prompt prompt) {

        IdGenerator.validateVersion(prompt.id(), "prompt");

        transactionTemplate.inTransaction(WRITE, handle -> {
            PromptDAO promptDAO = handle.attach(PromptDAO.class);

            promptDAO.save(workspaceId, prompt);

            return null;
        });

        return findById(workspaceId, prompt.id(), null, null);
    }

    @Override
    public PromptPage find(String name, UUID projectId, int page, int size, List<SortingField> sortingFields,
            List<? extends Filter> filters) {

        String workspaceId = requestContext.get().getWorkspaceId();
        String sortingFieldsSql = sortingQueryBuilder.toOrderBySql(sortingFields);

        String filtersSQL = Optional.ofNullable(filters)
                .flatMap(f -> filterQueryBuilder.toAnalyticsDbFilters(f, FilterStrategy.PROMPT))
                .orElse(null);

        Map<String, Object> filterMapping = Optional.ofNullable(filters)
                .map(filterQueryBuilder::toStateSQLMapping)
                .orElse(Map.of());

        return transactionTemplate.inTransaction(handle -> {
            PromptDAO promptDAO = handle.attach(PromptDAO.class);

            long total = promptDAO.count(name, workspaceId, projectId, filtersSQL, filterMapping);

            var offset = (page - 1) * size;

            List<Prompt> content = promptDAO.find(name, workspaceId, projectId, offset, size, sortingFieldsSql,
                    filtersSQL,
                    filterMapping);

            return PromptPage.builder()
                    .page(page)
                    .size(content.size())
                    .content(content)
                    .total(total)
                    .sortableBy(sortingFactory.getSortableFields())
                    .build();
        });
    }

    private UUID resolveProjectId(UUID projectId, String projectName, String workspaceId, String userName) {
        if (projectId != null) {
            projectService.validateProjectIdExists(projectId, workspaceId);
            return projectId;
        }
        if (StringUtils.isNotBlank(projectName)) {
            return projectService.getOrCreate(workspaceId, projectName, userName).id();
        }
        return null;
    }

    private Prompt getOrCreatePrompt(String workspaceId, String name, String userName,
            TemplateStructure templateStructure, UUID projectId) {

        // Deliberately not the workspace fallback used by the read path: resolving a create through a legacy
        // project-less prompt would version that prompt instead of creating the requested project-scoped one.
        Prompt prompt = findByNameScoped(workspaceId, name, projectId);

        if (prompt != null) {
            // For existing prompts, ignore the templateStructure parameter and use the existing prompt's structure.
            // Template structure is immutable after prompt creation.
            log.debug(
                    "Prompt '{}' already exists with template_structure '{}'. Ignoring requested template_structure '{}'.",
                    name, prompt.templateStructure().getValue(),
                    templateStructure != null ? templateStructure.getValue() : null);
            return prompt;
        }

        var newPrompt = Prompt.builder()
                .id(idGenerator.generateId())
                .name(name)
                .templateStructure(templateStructure)
                .projectId(projectId)
                .createdBy(userName)
                .lastUpdatedBy(userName)
                .build();

        return EntityConstraintHandler
                .handle(() -> savePrompt(workspaceId, newPrompt))
                .onErrorDo(() -> {
                    // The violation means a row with this exact (workspace, project, name) exists, so the
                    // scoped re-read normally finds it. If it does not, the conflict came from a constraint
                    // we cannot recover from — surface it rather than returning null for the caller to
                    // dereference.
                    Prompt existing = findByNameScoped(workspaceId, name, projectId);
                    if (existing == null) {
                        throw newPromptConflict();
                    }
                    return existing;
                });
    }

    /**
     * A request without a project keeps versioning the project-less prompt of that name, as before. When there is
     * none, the prompt is looked up and created in the Default Project, so no new prompt is stored without a project.
     */
    private Prompt getOrCreatePromptForUnspecifiedProject(String workspaceId, String name, String userName,
            TemplateStructure templateStructure) {
        return Optional.ofNullable(findByNameScoped(workspaceId, name, null))
                .orElseGet(() -> getOrCreatePrompt(workspaceId, name, userName, templateStructure,
                        projectService.getOrCreate(workspaceId, ProjectService.DEFAULT_PROJECT, userName).id()));
    }

    private Prompt findByNameScoped(String workspaceId, String name, UUID projectId) {
        return transactionTemplate.inTransaction(READ_ONLY, handle -> {
            PromptDAO promptDAO = handle.attach(PromptDAO.class);

            // A null projectId means "the project-less prompt", not "any project": passing it to findByName
            // would drop the project predicate and match another project's prompt of the same name.
            return projectId == null
                    ? promptDAO.findByNameWithoutProject(name, workspaceId)
                    : promptDAO.findByName(name, workspaceId, projectId);
        });
    }

    private Prompt findByName(String workspaceId, String name, UUID projectId) {
        return transactionTemplate.inTransaction(READ_ONLY, handle -> {
            PromptDAO promptDAO = handle.attach(PromptDAO.class);

            Prompt prompt = promptDAO.findByName(name, workspaceId, projectId);
            if (prompt == null && projectId != null) {
                prompt = promptDAO.findByNameWithoutProject(name, workspaceId);
                if (prompt != null) {
                    requestContext.get().setWorkspaceFallbackFor("Prompt", name);
                }
            }
            return prompt;
        });
    }

    @Override
    public Mono<PromptVersion> createPromptVersion(@NonNull CreatePromptVersion createPromptVersion) {

        String workspaceId = requestContext.get().getWorkspaceId();
        String workspaceName = requestContext.get().getWorkspaceName();
        String userName = requestContext.get().getUserName();

        if (createPromptVersion.version().id() != null) {
            IdGenerator.validateVersion(createPromptVersion.version().id(), "prompt version");
        }

        Set<String> environments = createPromptVersion.version().environments() == null
                ? Set.of()
                : createPromptVersion.version().environments().stream()
                        .filter(StringUtils::isNotBlank)
                        .map(String::strip)
                        .collect(toSet());

        Mono<Void> registerEnvironments = environments.isEmpty()
                ? Mono.empty()
                : environmentService.bulkCreate(environments, workspaceId, userName);

        return Offload.blocking(() -> resolvePrompt(createPromptVersion, workspaceId, userName))
                .flatMap(prompt -> registerEnvironments
                        .then(promptVersionLock(workspaceId, prompt.id(), () -> createVersion(createPromptVersion,
                                prompt, environments, workspaceId, workspaceName, userName))));
    }

    private Prompt resolvePrompt(CreatePromptVersion createPromptVersion, String workspaceId, String userName) {
        TemplateStructure templateStructure = createPromptVersion.templateStructure();

        UUID requestedProjectId = resolveProjectId(createPromptVersion.projectId(),
                createPromptVersion.projectName(), workspaceId, userName);

        return requestedProjectId == null
                ? getOrCreatePromptForUnspecifiedProject(workspaceId, createPromptVersion.name(), userName,
                        templateStructure)
                : getOrCreatePrompt(workspaceId, createPromptVersion.name(), userName, templateStructure,
                        requestedProjectId);
    }

    private PromptVersion createVersion(CreatePromptVersion createPromptVersion, Prompt prompt,
            Set<String> environments, String workspaceId, String workspaceName, String userName) {
        UUID projectId = prompt.projectId();

        PromptVersion unchanged = findUnchangedLatestVersion(workspaceId, prompt, createPromptVersion.version(),
                environments);
        if (unchanged != null) {
            log.info("Prompt version unchanged for prompt id '{}', returning latest version id '{}'",
                    prompt.id(), unchanged.id());
            return unchanged;
        }

        // Minted under the lock so id order follows version_number order: "latest" is read as max id
        UUID id = createPromptVersion.version().id() == null
                ? idGenerator.generateId()
                : createPromptVersion.version().id();
        String commit = createPromptVersion.version().commit() == null
                ? CommitUtils.getCommit(id)
                : createPromptVersion.version().commit();

        if (!environments.isEmpty()) {
            return createVersionWithEnvironment(workspaceId, workspaceName, userName, projectId, prompt,
                    createPromptVersion, id, commit, environments);
        }

        EntityConstraintHandler<PromptVersion> handler = EntityConstraintHandler.handle(() -> {
            PromptVersion promptVersion = createPromptVersion.version().toBuilder()
                    .promptId(prompt.id())
                    .createdBy(userName)
                    .id(id)
                    .commit(commit)
                    .build();

            var savedPromptVersion = savePromptVersion(workspaceId, projectId, promptVersion, prompt.name());
            postPromptCommittedEvent(savedPromptVersion, workspaceId, workspaceName, userName, projectId);

            return savedPromptVersion;
        });

        if (createPromptVersion.version().commit() != null) {
            return handler.withError(this::newVersionConflict);
        } else {
            // only retry if commit is not provided
            return handler.onErrorDo(() -> {
                var savedPromptVersion = retryableCreateVersion(workspaceId, createPromptVersion, prompt,
                        userName);
                postPromptCommittedEvent(savedPromptVersion, workspaceId, workspaceName, userName, projectId);

                return savedPromptVersion;
            });
        }
    }

    /**
     * Runs the SDKs' idempotent create check, so a client whose own check misfires doesn't pile up identical versions.
     *
     * @return the prompt's latest version when the request is a plain content save with the same content, otherwise
     *         {@code null} and the caller creates a new version
     */
    private PromptVersion findUnchangedLatestVersion(String workspaceId, Prompt prompt, PromptVersion request,
            Set<String> environments) {
        if (!isPlainContentSave(request, environments)) {
            return null;
        }

        PromptVersion latest = transactionTemplate.inTransaction(READ_ONLY,
                handle -> handle.attach(PromptVersionDAO.class).findLatestVersion(workspaceId, prompt.id()));

        if (!hasSameContent(prompt, latest, request)) {
            return null;
        }

        return latest.toBuilder()
                .variables(getVariables(latest.template(), latest.type()))
                .build();
    }

    /**
     * Whether the request only saves content. An explicit id, commit, environment, change description or tags asks
     * for a new version, and masks are versioned on their own.
     */
    private static boolean isPlainContentSave(PromptVersion request, Set<String> environments) {
        return request.id() == null
                && request.commit() == null
                && request.versionType() != PromptVersionType.MASK
                && CollectionUtils.isEmpty(environments)
                && StringUtils.isBlank(request.changeDescription())
                && CollectionUtils.isEmpty(request.tags());
    }

    /**
     * Whether the latest version has the requested type, template and metadata: the fields the SDKs compare.
     */
    private static boolean hasSameContent(Prompt prompt, PromptVersion latest, PromptVersion request) {
        return latest != null
                && latest.type() == request.type()
                && isSameTemplate(prompt, latest.template(), request.template())
                && isSameMetadata(latest.metadata(), request.metadata());
    }

    /**
     * Chat templates are compared as parsed JSON, so formatting differences alone don't make a new version.
     */
    private static boolean isSameTemplate(Prompt prompt, String latest, String requested) {
        if (prompt.templateStructure() == TemplateStructure.CHAT) {
            try {
                return JsonUtils.getJsonNodeFromString(latest).equals(JsonUtils.getJsonNodeFromString(requested));
            } catch (UncheckedIOException e) {
                log.info("Chat template of prompt id '{}' isn't valid JSON, comparing it as text: '{}'", prompt.id(),
                        e.getMessage());
                return latest.equals(requested);
            }
        }
        return latest.equals(requested);
    }

    /**
     * Null and empty metadata are the same, and numbers are compared by value. Empty metadata is checked on both sides
     * first, as the comparator expects two nodes.
     */
    private static boolean isSameMetadata(JsonNode latest, JsonNode requested) {
        if (isEmptyMetadata(latest) || isEmptyMetadata(requested)) {
            return isEmptyMetadata(latest) && isEmptyMetadata(requested);
        }
        return latest.equals(METADATA_VALUE_COMPARATOR, requested);
    }

    private static boolean isEmptyMetadata(JsonNode metadata) {
        return metadata == null || metadata.isNull() || (metadata.isObject() && metadata.isEmpty());
    }

    private PromptVersion createVersionWithEnvironment(String workspaceId, String workspaceName, String userName,
            UUID projectId, Prompt prompt, CreatePromptVersion createPromptVersion, UUID id, String commit,
            Set<String> environments) {
        Set<String> takenEnvs = transactionTemplate.<Set<String>>inTransaction(READ_ONLY, handle -> {
            PromptVersionDAO dao = handle.attach(PromptVersionDAO.class);
            return dao.findTakenEnvironments(prompt.id(), workspaceId, environments);
        });
        if (!takenEnvs.isEmpty()) {
            throw new EntityAlreadyExistsException(new ErrorMessage(409,
                    "Environments already mapped to another version: '%s'".formatted(takenEnvs)));
        }

        PromptVersion promptVersion = createPromptVersion.version().toBuilder()
                .promptId(prompt.id())
                .createdBy(userName)
                .id(id)
                .commit(commit)
                .environments(environments)
                .build();

        var saved = savePromptVersion(workspaceId, projectId, promptVersion, prompt.name());
        postPromptCommittedEvent(saved, workspaceId, workspaceName, userName, projectId);
        return saved;
    }

    private <T> Mono<T> promptVersionLock(String workspaceId, UUID promptId, Callable<T> action) {
        return lockService.executeWithLock(
                new LockService.Lock(PROMPT_VERSION_LOCK.formatted(workspaceId, promptId)),
                Offload.blocking(action));
    }

    @Override
    public void update(@NonNull UUID id, @NonNull Prompt prompt) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        EntityConstraintHandler
                .handle(() -> updatePrompt(id, prompt, userName, workspaceId))
                .withError(this::newPromptConflict);
    }

    private Prompt updatePrompt(UUID id, Prompt prompt, String userName, String workspaceId) {
        Prompt updatedPrompt = prompt.toBuilder()
                .lastUpdatedBy(userName)
                .id(id)
                .build();

        return transactionTemplate.inTransaction(WRITE, handle -> {
            PromptDAO promptDAO = handle.attach(PromptDAO.class);

            if (promptDAO.update(workspaceId, updatedPrompt, updatedPrompt.tags()) > 0) {
                log.info("Updated prompt with id '{}'", id);
            } else {
                log.info("Prompt with id '{}' not found", id);
                throw new NotFoundException(PROMPT_NOT_FOUND);
            }

            return updatedPrompt;
        });
    }

    @Override
    public void delete(@NonNull UUID id) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String workspaceName = requestContext.get().getWorkspaceName();
        String userName = requestContext.get().getUserName();

        var prompt = getById(id);

        transactionTemplate.inTransaction(WRITE, handle -> {
            PromptDAO promptDAO = handle.attach(PromptDAO.class);

            if (promptDAO.delete(id, workspaceId) > 0) {

                PromptVersionDAO promptVersionDAO = handle.attach(PromptVersionDAO.class);

                promptVersionDAO.deleteByPromptId(id, workspaceId);

                log.info("Deleted prompt with id '{}'", id);

            } else {
                log.info("Prompt with id '{}' not found", id);
            }

            return null;
        });

        postPromptsDeletedEvent(List.of(prompt), workspaceId, workspaceName, userName);
    }

    @Override
    public void delete(Set<UUID> ids) {
        if (ids.isEmpty()) {
            log.info("ids list is empty, returning");
            return;
        }

        var prompts = getByIds(ids);

        String workspaceId = requestContext.get().getWorkspaceId();
        String workspaceName = requestContext.get().getWorkspaceName();
        String userName = requestContext.get().getUserName();

        transactionTemplate.inTransaction(WRITE, handle -> {
            handle.attach(PromptDAO.class).delete(ids, workspaceId);
            return null;
        });

        postPromptsDeletedEvent(prompts, workspaceId, workspaceName, userName);
    }

    private PromptVersion retryableCreateVersion(String workspaceId, CreatePromptVersion request, Prompt prompt,
            String userName) {
        return EntityConstraintHandler.handle(() -> {
            UUID newId = idGenerator.generateId();

            PromptVersion promptVersion = request.version().toBuilder()
                    .promptId(prompt.id())
                    .createdBy(userName)
                    .id(newId)
                    .commit(CommitUtils.getCommit(newId))
                    .build();

            return savePromptVersion(workspaceId, prompt.projectId(), promptVersion, prompt.name());

        }).withRetry(3, this::newVersionConflict);
    }

    private PromptVersion savePromptVersion(String workspaceId, UUID projectId, PromptVersion promptVersion,
            String promptName) {
        log.info("Creating prompt version for prompt id '{}'", promptVersion.promptId());

        IdGenerator.validateVersion(promptVersion.id(), "prompt version");

        transactionTemplate.inTransaction(WRITE, handle -> {
            PromptVersionDAO promptVersionDAO = handle.attach(PromptVersionDAO.class);
            PromptDAO promptDAO = handle.attach(PromptDAO.class);

            PromptVersion toSave;
            if (promptVersion.versionType() != PromptVersionType.MASK) {
                int nextNumber = promptVersionDAO.findMaxVersionNumber(workspaceId, promptVersion.promptId()) + 1;
                toSave = promptVersion.toBuilder().versionNumber("v" + nextNumber).build();
            } else {
                toSave = promptVersion.toBuilder().versionNumber(null).build();
            }

            promptVersionDAO.save(workspaceId, toSave);
            if (!CollectionUtils.isEmpty(toSave.environments())) {
                List<UUID> envIds = toSave.environments().stream().map(ignored -> idGenerator.generateId()).toList();
                promptVersionDAO.saveEnvironments(envIds, workspaceId, toSave.promptId(), toSave.id(),
                        toSave.environments(), toSave.createdBy());
            }
            if (toSave.versionType() != PromptVersionType.MASK) {
                promptDAO.updateLastUpdatedAt(toSave.promptId(), workspaceId, toSave.createdBy());
            }

            return null;
        });

        log.info("Created Prompt version for prompt id '{}'", promptVersion.promptId());

        PromptVersion savedVersion = getById(workspaceId, promptVersion.id());
        trackPromptVersionCreated(savedVersion, projectId, workspaceId, promptName);
        return savedVersion;
    }

    private void trackPromptVersionCreated(PromptVersion promptVersion, UUID projectId, String workspaceId,
            String promptName) {
        if (DemoData.PROMPTS.contains(promptName)) {
            return;
        }
        Schedulers.boundedElastic().schedule(() -> {
            Map<String, String> properties = new HashMap<>();
            properties.put("prompt_version_id", Objects.toString(promptVersion.id(), ""));
            properties.put("prompt_id", Objects.toString(promptVersion.promptId(), ""));
            properties.put("workspace_id", Objects.toString(workspaceId, ""));
            properties.put("user_name", Objects.toString(promptVersion.createdBy(), ""));
            properties.put("version_type",
                    Optional.ofNullable(promptVersion.versionType()).orElse(PromptVersionType.PROMPT_VERSION)
                            .getValue());
            properties.put("date", Instant.now().toString());
            if (projectId != null) {
                properties.put("project_id", projectId.toString());
            }

            analyticsService.trackEvent(BI_EVENT_PROMPT_VERSION_CREATED, properties, promptVersion.createdBy());
        });
    }

    private PromptVersion getById(String workspaceId, UUID id) {
        PromptVersion promptVersion = transactionTemplate.inTransaction(READ_ONLY, handle -> {
            PromptVersionDAO promptVersionDAO = handle.attach(PromptVersionDAO.class);

            return promptVersionDAO.findByIds(List.of(id), workspaceId).getFirst();
        });

        return promptVersion.toBuilder()
                .variables(getVariables(promptVersion.template(), promptVersion.type()))
                .build();
    }

    @Override
    public Prompt getById(@NonNull UUID id) {
        return getById(id, null, null);
    }

    @Override
    public Prompt getById(@NonNull UUID id, UUID maskId) {
        return getById(id, maskId, null);
    }

    @Override
    public Prompt getById(@NonNull UUID id, UUID maskId, String environment) {
        String env = StringUtils.trimToNull(environment);

        if (maskId != null && env != null) {
            throw new BadRequestException(ENV_MASK_MUTUALLY_EXCLUSIVE);
        }

        return findById(requestContext.get().getWorkspaceId(), id, maskId, env);
    }

    private Prompt findById(String workspaceId, UUID id, UUID maskId, String env) {
        return transactionTemplate.inTransaction(READ_ONLY, handle -> {
            PromptDAO promptDAO = handle.attach(PromptDAO.class);

            Prompt prompt = promptDAO.findById(id, workspaceId, maskId, env);

            if (prompt == null) {
                throw new NotFoundException(PROMPT_NOT_FOUND);
            }

            if ((maskId != null || env != null) && prompt.requestedVersion() == null) {
                throw new NotFoundException(PROMPT_VERSION_NOT_FOUND);
            }

            return prompt.toBuilder()
                    .latestVersion(enrichWithVariables(prompt.latestVersion()))
                    .requestedVersion(enrichWithVariables(prompt.requestedVersion()))
                    .build();
        });
    }

    private PromptVersion enrichWithVariables(PromptVersion version) {
        return Optional.ofNullable(version)
                .map(v -> v.toBuilder()
                        .variables(getVariables(v.template(), v.type()))
                        .build())
                .orElse(null);
    }

    @Override
    public List<Prompt> getByIds(@NonNull Set<UUID> ids) {
        String workspaceId = requestContext.get().getWorkspaceId();

        return transactionTemplate.inTransaction(handle -> {
            PromptDAO promptDAO = handle.attach(PromptDAO.class);

            return promptDAO.findByIds(ids, workspaceId);
        });
    }

    @Override
    public List<PromptVersion> retrieveVersionsByIds(@NonNull List<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }

        String workspaceId = requestContext.get().getWorkspaceId();

        return transactionTemplate.inTransaction(READ_ONLY, handle -> {
            PromptVersionDAO promptVersionDAO = handle.attach(PromptVersionDAO.class);

            return promptVersionDAO.findByIds(ids, workspaceId).stream()
                    .map(this::enrichWithVariables)
                    .toList();
        });
    }

    @Override
    public Mono<Map<UUID, PromptVersion>> findVersionByIds(@NonNull Set<UUID> ids) {

        if (ids.isEmpty()) {
            return Mono.just(Map.of());
        }

        return makeMonoContextAware((userName, workspaceId) -> Mono.fromCallable(() -> {
            return transactionTemplate.inTransaction(READ_ONLY, handle -> {
                PromptVersionDAO promptVersionDAO = handle.attach(PromptVersionDAO.class);

                return promptVersionDAO.findByIds(ids, workspaceId).stream()
                        .collect(toMap(PromptVersion::id, promptVersion -> promptVersion.toBuilder()
                                .variables(getVariables(promptVersion.template(), promptVersion.type()))
                                .build()));
            });
        })
                .flatMap(versions -> {
                    if (versions.size() != ids.size()) {
                        return Mono.error(new NotFoundException(PROMPT_VERSION_NOT_FOUND));
                    }
                    return Mono.just(versions);
                })
                .subscribeOn(Schedulers.boundedElastic()));
    }

    public PromptVersion getVersionById(@NonNull String workspaceId, @NonNull UUID id) {
        PromptVersion promptVersion = transactionTemplate.inTransaction(READ_ONLY, handle -> {
            PromptVersionDAO promptVersionDAO = handle.attach(PromptVersionDAO.class);

            return promptVersionDAO.findByIds(List.of(id), workspaceId).stream().findFirst().orElse(null);
        });

        if (promptVersion == null) {
            throw new NotFoundException(PROMPT_VERSION_NOT_FOUND);
        }

        return promptVersion.toBuilder()
                .variables(getVariables(promptVersion.template(), promptVersion.type()))
                .build();
    }

    private Set<String> getVariables(String template, PromptType type) {
        if (template == null) {
            return null;
        }

        return TemplateParseUtils.extractVariables(template, type);
    }

    private EntityAlreadyExistsException newConflict(String alreadyExists) {
        log.info(alreadyExists);
        return new EntityAlreadyExistsException(new ErrorMessage(409, alreadyExists));
    }

    private EntityAlreadyExistsException newVersionConflict() {
        return newConflict(VERSION_ALREADY_EXISTS);
    }

    private EntityAlreadyExistsException newPromptConflict() {
        return newConflict(ALREADY_EXISTS);
    }

    @Override
    public PromptVersionPage getVersionsByPromptId(
            @NonNull UUID promptId,
            String search,
            int page,
            int size,
            @NonNull List<SortingField> sortingFields,
            List<? extends Filter> filters) {
        var workspaceId = requestContext.get().getWorkspaceId();
        var sortingFieldMapping = sortingFactoryPromptVersions.newFieldMapping(sortingFields);
        var sortingFieldsSql = sortingQueryBuilder.toOrderBySql(sortingFields, sortingFieldMapping);
        var filtersSQL = Optional.ofNullable(filters)
                .flatMap(filter -> filterQueryBuilder.toAnalyticsDbFilters(filter, FilterStrategy.PROMPT_VERSION))
                .orElse(null);
        var filterMapping = Optional.ofNullable(filters)
                .map(filter -> filterQueryBuilder.toStateSQLMapping(filter, FilterStrategy.PROMPT_VERSION))
                .orElse(Map.of());
        return transactionTemplate.inTransaction(READ_ONLY, handle -> {
            var dao = handle.attach(PromptVersionDAO.class);
            var total = dao.findCount(workspaceId, promptId, search, filtersSQL, filterMapping);
            var offset = (page - 1) * size;
            var content = dao.find(
                    workspaceId, promptId, search, offset, size, sortingFieldsSql, filtersSQL, filterMapping);
            return PromptVersionPage.builder()
                    .page(page)
                    .size(content.size())
                    .content(content)
                    .total(total)
                    .sortableBy(sortingFactoryPromptVersions.getSortableFields())
                    .build();
        });
    }

    @Override
    public PromptVersion getVersionById(@NonNull UUID id) {
        String workspaceId = requestContext.get().getWorkspaceId();
        return getVersionById(workspaceId, id);
    }

    @Override
    public PromptVersion getVersionByNumber(@NonNull UUID promptId, @NonNull String versionNumber) {
        String workspaceId = requestContext.get().getWorkspaceId();

        PromptVersion promptVersion = transactionTemplate.inTransaction(READ_ONLY, handle -> {
            PromptVersionDAO promptVersionDAO = handle.attach(PromptVersionDAO.class);
            return promptVersionDAO.findByVersionNumber(promptId, versionNumber, workspaceId);
        });

        if (promptVersion == null) {
            throw new NotFoundException(PROMPT_VERSION_NOT_FOUND);
        }

        return promptVersion.toBuilder()
                .variables(getVariables(promptVersion.template(), promptVersion.type()))
                .build();
    }

    @Override
    public int updateVersions(@NonNull PromptVersionBatchUpdate update) {
        var workspaceId = requestContext.get().getWorkspaceId();
        log.info("Updating prompt versions on workspaceId '{}', size '{}', mergeTags '{}'",
                workspaceId, update.ids().size(), update.mergeTags());
        int updatedCount = transactionTemplate.inTransaction(WRITE, handle -> {
            var dao = handle.attach(PromptVersionDAO.class);
            return dao.update(workspaceId, update.ids(), update, update.mergeTags());
        });
        log.info("Successfully updated prompt versions on workspaceId '{}', size '{}', mergeTags '{}'",
                workspaceId, updatedCount, update.mergeTags());
        return updatedCount;
    }

    @Override
    public Mono<Void> setVersionEnvironment(@NonNull UUID versionId, Set<String> environments) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        Set<String> envs = environments == null
                ? Set.of()
                : environments.stream()
                        .filter(StringUtils::isNotBlank)
                        .map(String::strip)
                        .collect(toSet());

        return Offload.blocking(() -> validateVersionEnvironments(workspaceId, versionId, envs))
                .flatMap(promptId -> promptVersionLock(workspaceId, promptId,
                        () -> replaceVersionEnvironments(workspaceId, userName, promptId, versionId, envs)))
                .doOnSuccess(ignored -> log.info("Set environments '{}' on prompt version '{}'", envs, versionId))
                .then();
    }

    /**
     * @return the id of the prompt the version belongs to
     */
    private UUID validateVersionEnvironments(String workspaceId, UUID versionId, Set<String> envs) {
        PromptVersion version = getVersionById(workspaceId, versionId);

        if (version.versionType() == PromptVersionType.MASK) {
            throw new BadRequestException(MASK_ENV_NOT_ALLOWED);
        }

        if (!CollectionUtils.isEmpty(envs)) {
            Set<String> existing = environmentService.findExistingNames(envs, workspaceId);
            if (existing.size() != envs.size()) {
                Set<String> missing = new HashSet<>(envs);
                missing.removeAll(existing);
                throw new ConflictException(
                        "Environments do not exist in the workspace: '%s'".formatted(missing));
            }
        }

        return version.promptId();
    }

    private Void replaceVersionEnvironments(String workspaceId, String userName, UUID promptId, UUID versionId,
            Set<String> envs) {
        return transactionTemplate.inTransaction(WRITE, handle -> {
            PromptVersionDAO dao = handle.attach(PromptVersionDAO.class);

            Set<String> currentEnvs = dao.findVersionEnvironments(versionId, workspaceId);

            Set<String> toAdd = new HashSet<>(envs);
            toAdd.removeAll(currentEnvs);

            Set<String> toRemove = new HashSet<>(currentEnvs);
            toRemove.removeAll(envs);

            if (!CollectionUtils.isEmpty(toRemove)) {
                dao.closeVersionEnvironmentsForNames(versionId, workspaceId, toRemove);
            }
            if (!CollectionUtils.isEmpty(toAdd)) {
                dao.closeEnvOwnershipsForPrompt(promptId, workspaceId, toAdd);
                List<UUID> envIds = toAdd.stream().map(ignored -> idGenerator.generateId()).toList();
                dao.saveEnvironments(envIds, workspaceId, promptId, versionId, toAdd, userName);
            }
            return null;
        });
    }

    @Override
    public PromptVersion retrievePromptVersion(@NonNull String name, String commit, String environment,
            String versionNumber, String projectName) {
        String workspaceId = requestContext.get().getWorkspaceId();
        if (StringUtils.isBlank(projectName)) {
            return retrievePromptVersion(name, commit, environment, versionNumber, (UUID) null);
        }

        // An unresolved project must not degrade into a workspace-wide search: that would match another
        // project's prompt of the same name, which is the cross-project read this scoping removes.
        UUID projectId = projectService.findProjectIdByName(workspaceId, projectName)
                .orElseThrow(() -> new NotFoundException(PROMPT_NOT_FOUND));

        return retrievePromptVersion(name, commit, environment, versionNumber, projectId);
    }

    private PromptVersion retrievePromptVersion(@NonNull String name, String commit, String environment,
            String versionNumber, UUID projectId) {
        String env = StringUtils.trimToNull(environment);
        String trimmedCommit = StringUtils.trimToNull(commit);
        String trimmedVersionNumber = StringUtils.trimToNull(versionNumber);

        String workspaceId = requestContext.get().getWorkspaceId();

        Prompt prompt = findByName(workspaceId, name, projectId);

        return transactionTemplate.inTransaction(READ_ONLY, handle -> {
            PromptVersionDAO promptVersionDAO = handle.attach(PromptVersionDAO.class);

            if (prompt == null) {
                throw new NotFoundException(PROMPT_NOT_FOUND);
            }

            PromptVersion promptVersion;
            if (env != null) {
                promptVersion = promptVersionDAO.findByEnvironment(prompt.id(), env, workspaceId);
            } else if (trimmedVersionNumber != null) {
                promptVersion = promptVersionDAO.findByVersionNumber(prompt.id(), trimmedVersionNumber, workspaceId);
            } else if (trimmedCommit != null) {
                promptVersion = promptVersionDAO.findByCommit(prompt.id(), trimmedCommit, workspaceId);
            } else {
                promptVersion = promptVersionDAO.findLatestVersion(workspaceId, prompt.id());
            }

            if (promptVersion == null) {
                throw new NotFoundException(PROMPT_VERSION_NOT_FOUND);
            }

            return promptVersion.toBuilder()
                    .variables(getVariables(promptVersion.template(), promptVersion.type()))
                    .build();
        });
    }

    @Override
    public Mono<PromptVersion> restorePromptVersion(@NonNull UUID promptId, @NonNull UUID versionId) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        log.info("Restoring prompt version with id '{}' for prompt id '{}' on workspace_id '{}'",
                versionId, promptId, workspaceId);

        return Offload.blocking(() -> getVersionToRestore(workspaceId, promptId, versionId))
                .flatMap(versionToRestore -> Offload.blocking(() -> findById(workspaceId, promptId, null, null))
                        .flatMap(prompt -> promptVersionLock(workspaceId, promptId,
                                () -> restoreVersion(workspaceId, userName, prompt, versionToRestore))))
                .doOnSuccess(ignored -> log.info(
                        "Successfully restored prompt version with id '{}' for prompt id '{}' on workspace_id '{}'",
                        versionId, promptId, workspaceId));
    }

    private PromptVersion getVersionToRestore(String workspaceId, UUID promptId, UUID versionId) {
        PromptVersion versionToRestore = getVersionById(workspaceId, versionId);

        // Verify the version belongs to the specified prompt
        if (!versionToRestore.promptId().equals(promptId)) {
            throw new NotFoundException("Prompt version not found for the specified prompt");
        }

        return versionToRestore;
    }

    private PromptVersion restoreVersion(String workspaceId, String userName, Prompt prompt,
            PromptVersion versionToRestore) {
        String versionRef = StringUtils.defaultIfBlank(versionToRestore.versionNumber(), versionToRestore.commit());

        // Create a new version with the content from the old version
        UUID newVersionId = idGenerator.generateId();

        PromptVersion newVersion = versionToRestore.toBuilder()
                .id(newVersionId)
                .commit(CommitUtils.getCommit(newVersionId))
                .createdBy(userName)
                .changeDescription("Restored from version " + versionRef)
                .tags(null) // Don't propagate tags to restored version
                .environments(null) // Don't propagate environment ownership to restored version
                .build();

        return EntityConstraintHandler
                .handle(() -> savePromptVersion(workspaceId, prompt.projectId(), newVersion, prompt.name()))
                .onErrorDo(() -> retryableCreateVersion(workspaceId,
                        CreatePromptVersion.builder()
                                .name(prompt.name())
                                .version(newVersion)
                                .build(),
                        prompt, userName));
    }

    @Override
    public Mono<Map<UUID, PromptVersionInfo>> getVersionsInfoByVersionsIds(@NonNull Set<UUID> versionsIds) {

        if (versionsIds.isEmpty()) {
            return Mono.just(Map.of());
        }

        return makeMonoContextAware((userName, workspaceId) -> Mono
                .fromCallable(() -> transactionTemplate.inTransaction(READ_ONLY, handle -> {
                    PromptVersionDAO promptVersionDAO = handle.attach(PromptVersionDAO.class);

                    return promptVersionDAO.findPromptVersionInfoByVersionsIds(versionsIds, workspaceId).stream()
                            .collect(toMap(PromptVersionInfo::id, Function.identity()));
                })).subscribeOn(Schedulers.boundedElastic()));
    }

    @Override
    public Prompt getByCommit(@NonNull String commit) {
        String workspaceId = requestContext.get().getWorkspaceId();

        return transactionTemplate.inTransaction(READ_ONLY, handle -> {
            PromptDAO promptDAO = handle.attach(PromptDAO.class);

            List<Prompt> matches = promptDAO.findByCommit(commit, workspaceId);

            if (matches.isEmpty()) {
                throw new NotFoundException(PROMPT_VERSION_NOT_FOUND);
            }

            if (matches.size() > 1) {
                throw new ConflictException(
                        "Ambiguous commit: multiple prompt versions found for commit '%s'".formatted(commit));
            }

            return matches.getFirst();
        });
    }

    @Override
    public List<PromptVersionLink> getByCommits(@NonNull List<String> commits) {
        if (commits.isEmpty()) {
            return List.of();
        }

        String workspaceId = requestContext.get().getWorkspaceId();

        return transactionTemplate.inTransaction(READ_ONLY, handle -> {
            PromptDAO promptDAO = handle.attach(PromptDAO.class);

            Map<String, PromptVersionLink> linksByCommit = promptDAO
                    .findPromptsByCommits(commits, workspaceId).stream()
                    .collect(toMap(PromptVersionLink::commit, Function.identity(),
                            (existing, duplicate) -> existing));

            return commits.stream()
                    .map(commit -> linksByCommit.getOrDefault(commit,
                            PromptVersionLink.builder()
                                    .commit(commit)
                                    .build()))
                    .toList();
        });
    }

    private void postPromptCommittedEvent(PromptVersion promptVersion, String workspaceId, String workspaceName,
            String userName, UUID projectId) {
        if (promptVersion.versionType() == PromptVersionType.MASK) {
            return;
        }
        eventBus.post(AlertEvent.builder()
                .eventType(PROMPT_COMMITTED)
                .workspaceId(workspaceId)
                .workspaceName(workspaceName)
                .userName(userName)
                .projectId(projectId)
                .payload(promptVersion)
                .build());
    }

    private void postPromptsDeletedEvent(List<Prompt> prompts, String workspaceId, String workspaceName,
            String userName) {
        prompts.stream()
                .collect(groupingBy(p -> Optional.ofNullable(p.projectId())))
                .forEach((projectId, projectPrompts) -> eventBus.post(AlertEvent.builder()
                        .eventType(PROMPT_DELETED)
                        .userName(userName)
                        .workspaceId(workspaceId)
                        .workspaceName(workspaceName)
                        .projectId(projectId.orElse(null))
                        .payload(projectPrompts)
                        .build()));
    }

}

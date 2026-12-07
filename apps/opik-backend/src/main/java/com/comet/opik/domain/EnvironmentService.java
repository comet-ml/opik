package com.comet.opik.domain;

import com.comet.opik.api.Environment;
import com.comet.opik.api.Environment.EnvironmentPage;
import com.comet.opik.api.EnvironmentUpdate;
import com.comet.opik.api.error.EntityAlreadyExistsException;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.infrastructure.EnvironmentConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.bi.AnalyticsService;
import com.comet.opik.infrastructure.lock.LockService;
import com.comet.opik.utils.Offload;
import com.google.inject.ImplementedBy;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import reactor.core.publisher.Mono;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.sql.SQLIntegrityConstraintViolationException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;

@ImplementedBy(EnvironmentServiceImpl.class)
public interface EnvironmentService {

    List<String> AUTO_COLORS = List.of(
            "#64748b", "#8b5cf6", "#bf399e", "#f43f5e", "#ef4444",
            "#f97316", "#eab308", "#10b981", "#06b6d4", "#3b82f6");

    static String pickAutoColor(String name) {
        return AUTO_COLORS.get(Math.floorMod(name.hashCode(), AUTO_COLORS.size()));
    }

    Mono<Environment> create(Environment environment);

    /**
     * Creates the names the workspace doesn't hold yet, case-insensitively and up to its cap. Best effort: when another
     * caller holds the workspace's create lock past {@code environment.autoCreateLockWait}, it creates nothing.
     */
    Mono<Void> bulkCreate(Set<String> names, String workspaceId, String userName);

    boolean existsByName(String name, String workspaceId);

    Set<String> findExistingNames(Set<String> names, String workspaceId);

    Environment update(UUID id, EnvironmentUpdate environmentUpdate);

    Environment get(UUID id);

    EnvironmentPage find();

    void delete(Set<UUID> ids);
}

@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class EnvironmentServiceImpl implements EnvironmentService {

    private static final String ENVIRONMENT_NAME_CONFLICT_TEMPLATE = "Environment with name '%s' already exists in the workspace";
    private static final String ENVIRONMENT_LIMIT_REACHED_TEMPLATE = "Workspace already has the maximum of %d environments";
    private static final String ENVIRONMENT_CREATE_LOCK = "environment_create";
    private static final String ENVIRONMENT_CREATED_EVENT = "environment_created";
    private static final String SOURCE_MANUAL = "manual";
    private static final String SOURCE_INGESTION = "ingestion";
    private static final Pattern NAME_PATTERN = Pattern.compile(Environment.NAME_PATTERN);

    private final @NonNull TransactionTemplate template;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull AnalyticsService analyticsService;
    private final @NonNull LockService lockService;
    private final @NonNull @Config("environment") EnvironmentConfig environmentConfig;

    @Override
    public Mono<Environment> create(@NonNull Environment environment) {
        UUID id = Objects.requireNonNullElseGet(environment.id(), idGenerator::generateId);
        IdGenerator.validateVersion(id, "environment");

        String userName = requestContext.get().getUserName();
        String workspaceId = requestContext.get().getWorkspaceId();

        String color = StringUtils.isBlank(environment.color())
                ? EnvironmentService.pickAutoColor(environment.name())
                : environment.color();

        var newEnvironment = environment.toBuilder()
                .id(id)
                .color(color)
                .createdBy(userName)
                .lastUpdatedBy(userName)
                .build();

        return lockService.executeWithLock(
                new LockService.Lock(workspaceId, ENVIRONMENT_CREATE_LOCK),
                Offload.blocking(() -> {
                    try {
                        return template.inTransaction(WRITE, handle -> {
                            var repository = handle.attach(EnvironmentDAO.class);

                            long count = repository.countByWorkspace(workspaceId);
                            if (count >= environmentConfig.maxPerWorkspace()) {
                                throw newLimitReached();
                            }

                            repository.save(workspaceId, newEnvironment);
                            return newEnvironment;
                        });
                    } catch (UnableToExecuteStatementException e) {
                        if (e.getCause() instanceof SQLIntegrityConstraintViolationException) {
                            throw newNameConflict(newEnvironment.name());
                        }
                        throw e;
                    }
                }))
                .flatMap(saved -> Offload.blocking(() -> {
                    trackEnvironmentCreatedEvent(saved, workspaceId, userName, SOURCE_MANUAL, Instant.now());
                    return get(saved.id(), workspaceId);
                }));
    }

    @Override
    public Mono<Void> bulkCreate(@NonNull Set<String> names, @NonNull String workspaceId, @NonNull String userName) {
        List<String> validNames = names.stream()
                .filter(StringUtils::isNotBlank)
                .filter(name -> name.length() <= 150)
                .filter(name -> NAME_PATTERN.matcher(name).matches())
                .toList();

        if (validNames.isEmpty()) {
            log.debug("Skipping environment auto-create, every name is invalid, workspace_id '{}', nameCount '{}'",
                    workspaceId, names.size());
            return Mono.empty();
        }

        // Ingestion repeats the same few names on every batch, so nearly every call ends at this read, with no lock
        // and no write transaction
        return Offload.blocking(() -> template.inTransaction(READ_ONLY,
                handle -> findNamesToCreate(handle.attach(EnvironmentDAO.class), workspaceId, validNames)))
                .flatMap(namesToCreate -> {
                    if (namesToCreate.isEmpty()) {
                        log.debug("Skipping environment auto-create, every name exists, workspace_id '{}'",
                                workspaceId);
                        return Mono.<List<Environment>>empty();
                    }
                    return lockService.bestEffortLock(
                            new LockService.Lock(workspaceId, ENVIRONMENT_CREATE_LOCK),
                            Offload.blocking(() -> saveMissing(validNames, workspaceId, userName)),
                            Mono.<Void>fromRunnable(() -> log.info(
                                    "Skipping environment auto-create, create lock busy, workspace_id '{}'",
                                    workspaceId)),
                            environmentConfig.autoCreateLockLease().toJavaDuration(),
                            environmentConfig.autoCreateLockWait().toJavaDuration());
                })
                .flatMap(created -> {
                    if (created.isEmpty()) {
                        log.debug("Skipping environment auto-create, created by another caller, workspace_id '{}'",
                                workspaceId);
                        return Mono.<Void>empty();
                    }
                    log.info("Auto-created '{}' environments for workspace_id '{}'", created.size(), workspaceId);
                    return Offload.blocking(() -> {
                        Instant now = Instant.now();
                        created.forEach(
                                env -> trackEnvironmentCreatedEvent(env, workspaceId, userName, SOURCE_INGESTION, now));
                    });
                });
    }

    /** Checks again under the lock: another caller may have created some of the names since the first read. */
    private List<Environment> saveMissing(List<String> names, String workspaceId, String userName) {
        return template.inTransaction(WRITE, handle -> {
            var repository = handle.attach(EnvironmentDAO.class);

            List<Environment> environments = findNamesToCreate(repository, workspaceId, names).stream()
                    .map(name -> Environment.builder()
                            .id(idGenerator.generateId())
                            .name(name)
                            .color(EnvironmentService.pickAutoColor(name))
                            .build())
                    .toList();

            if (!environments.isEmpty()) {
                repository.saveBatch(workspaceId, userName, environments);
            }
            return environments;
        });
    }

    private List<String> findNamesToCreate(EnvironmentDAO repository, String workspaceId, List<String> names) {
        Set<String> existingLowercaseNames = repository.findAllNames(workspaceId).stream()
                .map(name -> name.toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());

        long availableSlots = (long) environmentConfig.maxPerWorkspace() - existingLowercaseNames.size();
        if (availableSlots <= 0) {
            log.debug("Skipping environment auto-create, cap reached, workspace_id '{}', cap '{}'",
                    workspaceId, environmentConfig.maxPerWorkspace());
            return List.of();
        }

        return names.stream()
                .filter(name -> !existingLowercaseNames.contains(name.toLowerCase(Locale.ROOT)))
                .limit(availableSlots)
                .toList();
    }

    @Override
    public boolean existsByName(@NonNull String name, @NonNull String workspaceId) {
        return template.inTransaction(READ_ONLY, handle -> {
            var repository = handle.attach(EnvironmentDAO.class);
            return repository.countByName(workspaceId, name) > 0;
        });
    }

    @Override
    public Set<String> findExistingNames(Set<String> names, @NonNull String workspaceId) {
        if (CollectionUtils.isEmpty(names)) {
            return Set.of();
        }
        return template.inTransaction(READ_ONLY, handle -> handle.attach(EnvironmentDAO.class)
                .findNames(workspaceId, names));
    }

    private void trackEnvironmentCreatedEvent(Environment environment, String workspaceId, String userName,
            String source, Instant date) {
        analyticsService.trackEvent(ENVIRONMENT_CREATED_EVENT, Map.of(
                "environment_id", environment.id().toString(),
                "environment_name", environment.name(),
                "workspace_id", workspaceId,
                "user_name", userName,
                "source", source,
                "date", date.toString()), userName);
    }

    @Override
    public Environment update(@NonNull UUID id, @NonNull EnvironmentUpdate update) {
        String userName = requestContext.get().getUserName();
        String workspaceId = requestContext.get().getWorkspaceId();

        try {
            template.inTransaction(WRITE, handle -> {
                var repository = handle.attach(EnvironmentDAO.class);

                Environment existing = repository.fetch(id, workspaceId)
                        .orElseThrow(this::createNotFoundError);

                repository.update(existing.id(),
                        workspaceId,
                        update.name(),
                        update.description(),
                        update.color(),
                        update.position(),
                        userName);

                return null;
            });

            analyticsService.trackEvent("environment_updated", Map.of(
                    "environment_id", id.toString(),
                    "workspace_id", workspaceId,
                    "user_name", userName,
                    "date", Instant.now().toString()));

            return get(id, workspaceId);
        } catch (UnableToExecuteStatementException e) {
            if (e.getCause() instanceof SQLIntegrityConstraintViolationException) {
                throw newNameConflict(update.name());
            }
            throw e;
        }
    }

    @Override
    public Environment get(@NonNull UUID id) {
        return get(id, requestContext.get().getWorkspaceId());
    }

    private Environment get(UUID id, String workspaceId) {
        return template.inTransaction(READ_ONLY, handle -> {
            var repository = handle.attach(EnvironmentDAO.class);
            return repository.fetch(id, workspaceId).orElseThrow(this::createNotFoundError);
        });
    }

    @Override
    public EnvironmentPage find() {
        String workspaceId = requestContext.get().getWorkspaceId();

        List<Environment> environments = template.inTransaction(READ_ONLY,
                handle -> handle.attach(EnvironmentDAO.class).findAll(workspaceId));

        if (environments.isEmpty()) {
            return EnvironmentPage.empty();
        }

        return new EnvironmentPage(1, environments.size(), environments.size(), environments,
                List.of("created_at"));
    }

    @Override
    public void delete(@NonNull Set<UUID> ids) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        if (ids.isEmpty()) {
            log.info("ids list is empty for environments delete, on workspace_id '{}'", workspaceId);
            return;
        }

        template.inTransaction(WRITE, handle -> {
            handle.attach(EnvironmentDAO.class).delete(ids, workspaceId);
            return null;
        });

        analyticsService.trackEvent("environment_deleted", Map.of(
                "environment_ids", ids.stream().map(UUID::toString).toList().toString(),
                "workspace_id", workspaceId,
                "user_name", userName,
                "date", Instant.now().toString()));
    }

    private NotFoundException createNotFoundError() {
        String message = "Environment not found";
        log.info(message);
        return new NotFoundException(message,
                Response.status(Response.Status.NOT_FOUND).entity(new ErrorMessage(List.of(message))).build());
    }

    private EntityAlreadyExistsException newNameConflict(String name) {
        String message = ENVIRONMENT_NAME_CONFLICT_TEMPLATE.formatted(name);
        log.info(message);
        return new EntityAlreadyExistsException(new ErrorMessage(List.of(message)));
    }

    private ClientErrorException newLimitReached() {
        String message = ENVIRONMENT_LIMIT_REACHED_TEMPLATE.formatted(environmentConfig.maxPerWorkspace());
        log.info(message);
        return new ClientErrorException(
                Response.status(Response.Status.CONFLICT)
                        .entity(new ErrorMessage(List.of(message)))
                        .build());
    }
}

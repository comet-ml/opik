package com.comet.opik.domain;

import com.comet.opik.api.Alert;
import com.comet.opik.api.AlertEventType;
import com.comet.opik.api.AlertTrigger;
import com.comet.opik.api.AlertTriggerConfig;
import com.comet.opik.api.AlertTriggerConfigType;
import com.comet.opik.api.AlertType;
import com.comet.opik.api.Webhook;
import com.comet.opik.api.WebhookExamples;
import com.comet.opik.api.WebhookTestResult;
import com.comet.opik.api.error.EntityAlreadyExistsException;
import com.comet.opik.api.events.webhooks.WebhookEvent;
import com.comet.opik.api.filter.Filter;
import com.comet.opik.api.resources.v1.events.webhooks.WebhookHttpClient;
import com.comet.opik.api.sorting.SortingFactoryAlerts;
import com.comet.opik.api.sorting.SortingField;
import com.comet.opik.domain.alerts.AlertEventBridgePublisher;
import com.comet.opik.domain.filter.FilterQueryBuilder;
import com.comet.opik.domain.filter.FilterStrategy;
import com.comet.opik.domain.llm.ProviderFailures;
import com.comet.opik.domain.sorting.SortingQueryBuilder;
import com.comet.opik.infrastructure.EncryptionUtils;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.cache.Cacheable;
import com.comet.opik.infrastructure.net.LoggableUrl;
import com.comet.opik.utils.MaskedSecretTokenSerializer;
import com.comet.opik.utils.MaskedValues;
import com.comet.opik.utils.RetryUtils;
import com.fasterxml.uuid.Generators;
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
import org.apache.hc.core5.http.HttpStatus;
import org.jdbi.v3.core.Handle;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.comet.opik.api.AlertTriggerConfig.OPERATOR_CONFIG_KEY;
import static com.comet.opik.api.AlertTriggerConfig.THRESHOLD_CONFIG_KEY;
import static com.comet.opik.api.AlertTriggerConfig.WINDOW_CONFIG_KEY;
import static com.comet.opik.api.resources.v1.events.webhooks.pagerduty.PagerDutyWebhookPayloadMapper.ROUTING_KEY_METADATA_KEY;
import static com.comet.opik.api.resources.v1.events.webhooks.slack.AlertPayloadAdapter.deserializeEventPayload;
import static com.comet.opik.api.resources.v1.events.webhooks.slack.AlertPayloadAdapter.prepareWebhookPayload;
import static com.comet.opik.api.resources.v1.events.webhooks.slack.AlertPayloadAdapter.webhookEventPayloadPerType;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;
import static com.comet.opik.utils.AsyncUtils.setRequestContext;

@ImplementedBy(AlertServiceImpl.class)
public interface AlertService {

    UUID create(Alert alert);

    void update(UUID id, Alert alert);

    Alert.AlertPage find(int page, int size, List<SortingField> sortingFields, List<? extends Filter> filters);

    Alert.AlertPage find(int page, int size, List<SortingField> sortingFields, List<? extends Filter> filters,
            UUID projectId);

    Alert getById(UUID id);

    List<Alert> findAllByWorkspaceAndEventTypes(String workspaceId, Set<AlertEventType> eventTypes);

    Alert getByIdAndWorkspace(UUID id, String workspaceId);

    void deleteBatch(Set<UUID> ids);

    WebhookTestResult testWebhook(Alert alert);

    WebhookExamples getWebhookExamples(AlertType alertType);
}

@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class AlertServiceImpl implements AlertService {

    private static final String ALERT_ALREADY_EXISTS = "Alert already exists";
    private static final String ALERT_NOT_FOUND = "Alert not found";

    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull TransactionTemplate transactionTemplate;
    private final @NonNull SortingQueryBuilder sortingQueryBuilder;
    private final @NonNull FilterQueryBuilder filterQueryBuilder;
    private final @NonNull SortingFactoryAlerts sortingFactory;
    private final @NonNull WebhookHttpClient webhookHttpClient;

    private final static EnumMap<AlertEventType, String> TEST_PAYLOAD = new EnumMap<>(Map.of(
            AlertEventType.TRACE_ERRORS,
            """
                    {
                      "event_type": "TRACE_ERRORS",
                      "metric_name": "trace:errors",
                      "metric_value": "15",
                      "threshold": "10",
                      "window_seconds": "3600",
                      "project_ids": "0198ec68-6e06-7253-a20b-d35c9252b9ba,0198ec68-6e06-7253-a20b-d35c9252b9bb",
                      "project_names": "Demo Project,Default Project"
                    }
                    """,
            AlertEventType.TRACE_FEEDBACK_SCORE,
            """
                    {
                      "event_type": "TRACE_FEEDBACK_SCORE",
                      "metric_name": "trace:feedback_score",
                      "metric_value": "0.7500",
                      "threshold": "0.5",
                      "window_seconds": "3600",
                      "project_ids": "0198ec68-6e06-7253-a20b-d35c9252b9ba,0198ec68-6e06-7253-a20b-d35c9252b9bb",
                      "project_names": "Demo Project,Default Project"
                    }
                    """,
            AlertEventType.TRACE_THREAD_FEEDBACK_SCORE,
            """
                    {
                      "event_type": "TRACE_THREAD_FEEDBACK_SCORE",
                      "metric_name": "trace_thread:feedback_score",
                      "metric_value": "0.7500",
                      "threshold": "0.5",
                      "window_seconds": "3600",
                      "project_ids": "0198ec68-6e06-7253-a20b-d35c9252b9ba,0198ec68-6e06-7253-a20b-d35c9252b9bb",
                      "project_names": "Demo Project,Default Project"
                    }
                    """,
            AlertEventType.PROMPT_CREATED,
            """
                    {
                      "id": "0198c90a-46ca-70e2-944d-cac10720ab66",
                      "name": "Opik SDK Assistant - System Prompt",
                      "description": "System prompt for Opik SDK assistant to help users with technical questions",
                      "tags": ["system", "assistant"],
                      "created_at": "2025-08-27T10:00:00Z",
                      "created_by": "test-user",
                      "last_updated_at": "2025-08-27T10:00:00Z",
                      "last_updated_by": "test-user"
                    }
                    """,
            AlertEventType.PROMPT_COMMITTED,
            """
                    {
                      "id": "0198c90a-46c6-78ef-90d9-62ed986afb80",
                      "prompt_id": "0198c90a-46ca-70e2-944d-cac10720ab66",
                      "commit": "986afb80",
                      "template": "You are an Opik expert and know how to explain Comet SDK concepts in simple terms. Keep the answers short and don't try to make up answers that you don't know.",
                      "type": "mustache",
                      "metadata": {
                        "version": "1.0",
                        "model": "gpt-4"
                      },
                      "created_at": "2025-08-27T10:00:00Z",
                      "created_by": "test-user"
                    }
                    """,
            AlertEventType.PROMPT_DELETED,
            """
                    [
                        {
                          "id": "0198c90a-46ca-70e2-944d-cac10720ab66",
                          "name": "Old System Prompt",
                          "description": "Deprecated system prompt that is no longer in use",
                          "tags": ["deprecated"],
                          "created_at": "2025-07-15T10:00:00Z",
                          "created_by": "test-user",
                          "last_updated_at": "2025-08-27T10:00:00Z",
                          "last_updated_by": "test-user",
                          "latest_version": {
                              "id": "0198c90a-46c6-78ef-90d9-62ed986afb80",
                              "commit": "986afb80",
                              "template": "You are an Opik expert and know how to explain Comet SDK concepts in simple terms. Keep the answers short and don't try to make up answers that you don't know.",
                              "type": "mustache",
                              "created_at": "2025-08-27T10:00:00Z",
                              "created_by": "test-user"
                          }
                        }
                    ]
                    """,
            AlertEventType.TRACE_GUARDRAILS_TRIGGERED,
            """
                    [
                        {
                          "id": "0198ec7e-e999-7537-bbbb-fc5db24face8",
                          "entity_id": "0198ec7e-e844-7537-aaaa-fc5db24face7",
                          "project_id": "0198ec68-6e06-7253-a20b-d35c9252b9ba",
                          "project_name": "Demo Project",
                          "name": "PII",
                          "result": "failed",
                          "details": {
                            "detected_entities": ["EMAIL", "PHONE_NUMBER"],
                            "message": "PII detected in response: email address and phone number"
                          }
                        }
                    ]
                    """,
            AlertEventType.EXPERIMENT_FINISHED,
            """
                    [
                        {
                                "id": "0198c90e-3884-7fe6-9236-168acd26d4bb",
                                "name": "opik-assistant-v1",
                                "dataset_id": "0198c909-9294-7d3a-a3c2-7511f46a9ef0",
                                "metadata": {
                                    "model": "gpt-4o-mini",
                                    "prompts": [
                                        "You are an instructor for technical executives that want to extract value of AI models.\\n        If you know the answer to the question, respond by stating that it is possible to do what is being asked,\\n        but without going into technical details on how to do it.\\n        Make sure you include in your answer:\\n        - A description of the lifecycle of a machine learning model\\n        - Where in this lifecycle the current question is relevant\\n        - The business benefits of implementing the provided answer\\n        - An estimation of the time and cost of implementing the provided answer"
                                    ]
                                },
                                "type": "regular"
                            }
                    ]
                    """,
            AlertEventType.TRACE_COST,
            """
                    {
                      "event_type": "TRACE_COST",
                      "metric_name": "trace:cost",
                      "metric_value": "150.75",
                      "threshold": "100.00",
                      "window_seconds": "3600",
                      "project_ids": "0198ec68-6e06-7253-a20b-d35c9252b9ba,0198ec68-6e06-7253-a20b-d35c9252b9bb",
                      "project_names": "Demo Project,Default Project"
                    }
                    """,
            AlertEventType.TRACE_LATENCY,
            """
                    {
                      "event_type": "TRACE_LATENCY",
                      "metric_name": "trace:latency",
                      "metric_value": "5250.5000",
                      "threshold": "5",
                      "window_seconds": "1800",
                      "project_ids": "0198ec68-6e06-7253-a20b-d35c9252b9ba,0198ec68-6e06-7253-a20b-d35c9252b9bb",
                      "project_names": "Demo Project,Default Project"
                    }
                    """));

    private static final Alert DUMMY_ALERT = Alert.builder()
            .id(UUID.fromString("01234567-89ab-cdef-0123-456789abcdef"))
            .name("Example Alert")
            .enabled(true)
            .webhook(Webhook.builder()
                    .build())
            .metadata(Map.of(ROUTING_KEY_METADATA_KEY, "example-routing-key"))
            .build();

    private static final Map<AlertType, WebhookExamples> WEBHOOK_EXAMPLES = prepareWebhookPayloadExamples();

    @Override
    public UUID create(@NonNull Alert alert) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        validateNoProjectScopeConflict(alert);
        validateGroupIndices(alert);
        validateThresholdConfigs(alert);
        validateCustomFields(alert);
        var newAlert = prepareAlert(withStoredSecrets(alert, null), userName, workspaceId);

        return EntityConstraintHandler
                .handle(() -> saveAlert(newAlert, workspaceId))
                .withError(this::newAlertConflict);
    }

    //TODO: Now endpoint is used to update alert/webhook and create/update/delete triggers and trigger configs.
    // Should be split into separate endpoints in the future
    @Override
    public void update(@NonNull UUID id, @NonNull Alert alert) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        // Ensure the alert exists, will throw NotFoundException if not
        var existingAlert = getById(id);

        validateNoProjectScopeConflict(alert);
        validateGroupIndices(alert);
        validateThresholdConfigs(alert);
        validateCustomFields(alert);

        alert = withStoredSecrets(alert, existingAlert).toBuilder()
                .createdBy(existingAlert.createdBy())
                .createdAt(existingAlert.createdAt())
                .build();

        // Prepare new updated alert with the same ID
        var newAlert = prepareAlert(alert, userName, workspaceId);

        transactionTemplate.inTransaction(WRITE, handle -> {
            // Delete existing alert and all its related entities (triggers, trigger configs, webhook)
            deleteBatch(handle, Set.of(id));

            // Save updated alert
            saveAlert(handle, newAlert, workspaceId);

            return null;
        });
    }

    @Override
    public Alert.AlertPage find(int page, int size, List<SortingField> sortingFields, List<? extends Filter> filters) {
        return find(page, size, sortingFields, filters, null);
    }

    @Override
    public Alert.AlertPage find(int page, int size, List<SortingField> sortingFields, List<? extends Filter> filters,
            UUID projectId) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String sortingFieldsSql = sortingQueryBuilder.toOrderBySql(sortingFields);

        String filtersSQL = Optional.ofNullable(filters)
                .flatMap(f -> FilterQueryBuilder.toAnalyticsDbFilters(f, FilterStrategy.ALERT))
                .orElse(null);

        Map<String, Object> filterMapping = Optional.ofNullable(filters)
                .map(filterQueryBuilder::toStateSQLMapping)
                .orElse(Map.of());

        return transactionTemplate.inTransaction(READ_ONLY, handle -> {
            AlertDAO alertDAO = handle.attach(AlertDAO.class);

            long total = alertDAO.count(workspaceId, filtersSQL, filterMapping, projectId);

            var offset = (page - 1) * size;

            List<Alert> content = alertDAO.find(workspaceId, offset, size, sortingFieldsSql, filtersSQL,
                    filterMapping, projectId);

            return Alert.AlertPage.builder()
                    .page(page)
                    .size(content.size())
                    .content(content)
                    .total(total)
                    .sortableBy(sortingFactory.getSortableFields())
                    .build();
        });
    }

    @Override
    public Alert getById(@NonNull UUID id) {
        String workspaceId = requestContext.get().getWorkspaceId();
        return getByIdAndWorkspace(id, workspaceId);
    }

    @Override
    @Cacheable(name = "alert_find_all_per_workspace", key = "$workspaceId +'-'+ $eventTypes", returnType = Alert.class, wrapperType = List.class)
    public List<Alert> findAllByWorkspaceAndEventTypes(String workspaceId, @NonNull Set<AlertEventType> eventTypes) {
        log.info("Fetching all enabled alerts for workspace '{}', eventTypes '{}'", workspaceId, eventTypes);
        return transactionTemplate.inTransaction(READ_ONLY, handle -> {
            AlertDAO alertDAO = handle.attach(AlertDAO.class);

            Set<String> eventTypeValues = eventTypes.stream()
                    .map(AlertEventType::getValue)
                    .collect(Collectors.toSet());

            return alertDAO.findByWorkspaceAndEventTypes(workspaceId, eventTypeValues);
        });
    }

    @Override
    public Alert getByIdAndWorkspace(@NonNull UUID id, @NonNull String workspaceId) {
        return transactionTemplate.inTransaction(READ_ONLY, handle -> {
            AlertDAO alertDAO = handle.attach(AlertDAO.class);

            Alert alert = alertDAO.findById(id, workspaceId);

            if (alert == null) {
                throw new NotFoundException(ALERT_NOT_FOUND);
            }

            return alert;
        });
    }

    @Override
    public void deleteBatch(@NonNull Set<UUID> ids) {
        transactionTemplate.inTransaction(WRITE, handle -> {
            deleteBatch(handle, ids);
            return null;
        });
    }

    @Override
    public WebhookTestResult testWebhook(@NonNull Alert alert) {
        String workspaceId = requestContext.get().getWorkspaceId();
        String userName = requestContext.get().getUserName();

        UUID alertId = alert.id();
        Alert stored = alertId == null
                ? null
                : transactionTemplate.inTransaction(READ_ONLY,
                        handle -> handle.attach(AlertDAO.class).findById(alertId, workspaceId));
        alert = withStoredSecrets(alert, stored);

        var event = prepareWebhookPayload(mapAlertToWebhookEvent(alert, workspaceId));

        return Mono.defer(() -> webhookHttpClient.sendWebhook(event))
                .contextWrite(ctx -> setRequestContext(ctx, userName, workspaceId))
                .subscribeOn(Schedulers.boundedElastic())
                .map(responseBody -> {
                    // the reply is returned to the caller, never logged
                    log.info("Successfully sent webhook: id='{}', type='{}', url='{}'",
                            event.getId(), event.getEventType(), LoggableUrl.of(event.getUrl()));

                    return WebhookTestResult.builder()
                            .status(WebhookTestResult.Status.SUCCESS)
                            .statusCode(200) // Success defaults to 200
                            .requestBody(event.getJsonPayload())
                            .errorMessage(null)
                            .build();
                })
                .onErrorResume(throwable -> {
                    log.error("Failed to send webhook: id='{}', type='{}', url='{}', error type '{}'",
                            event.getId(), event.getEventType(), LoggableUrl.of(event.getUrl()),
                            ProviderFailures.rootType(throwable));

                    // Extract status code from RetryableHttpException if available
                    int statusCode = (throwable instanceof RetryUtils.RetryableHttpException rhe)
                            ? rhe.getStatusCode()
                            : 0;

                    return Mono.just(WebhookTestResult.builder()
                            .status(WebhookTestResult.Status.FAILURE)
                            .statusCode(statusCode)
                            .requestBody(event.getJsonPayload())
                            .errorMessage(throwable.getMessage())
                            .build());
                })
                .block();
    }

    @Override
    public WebhookExamples getWebhookExamples(@NonNull AlertType alertType) {
        return WEBHOOK_EXAMPLES.get(alertType);
    }

    /** {@code stored} is null when nothing is stored, so a masked value can't be resolved. */
    private static Alert withStoredSecrets(Alert alert, Alert stored) {
        var webhook = alert.webhook();
        var storedWebhook = stored == null ? Webhook.builder().build() : stored.webhook();
        boolean sameUrl = stored != null && Objects.equals(webhook.url(), storedWebhook.url());
        return alert.toBuilder()
                .webhook(webhook.toBuilder()
                        .headers(MaskedValues.unmask(webhook.headers(), storedWebhook.headers(), sameUrl))
                        .secretToken(storedSecretTokenIfMasked(webhook.secretToken(), storedWebhook.secretToken(),
                                sameUrl))
                        .build())
                .build();
    }

    /**
     * Both tokens are encrypted. A token equal to the masked stored one is the stored one sent back: it is kept as
     * stored, not encrypted again.
     */
    private static String storedSecretTokenIfMasked(String secretToken, String storedSecretToken, boolean sameUrl) {
        if (secretToken == null) {
            return null;
        }
        String storedValue = storedSecretToken == null
                ? null
                : MaskedSecretTokenSerializer.decryptOrKeep(storedSecretToken);
        return MaskedValues.validateIsStoredValue("secret_token", EncryptionUtils.decrypt(secretToken),
                storedValue, sameUrl) ? storedSecretToken : secretToken;
    }

    private static WebhookEvent<Map<String, Object>> mapAlertToWebhookEvent(Alert alert, String workspaceId) {
        String eventId = Generators.timeBasedEpochGenerator().generate().toString();
        var eventType = CollectionUtils.isEmpty(alert.triggers())
                ? AlertEventType.TRACE_ERRORS
                : alert.triggers().getFirst().eventType();
        List<String> eventIds = List.of("0198ec7e-e844-7537-aaaa-fc5db24fb547");
        var alertId = alert.id() == null ? UUID.fromString("0198ec7e-e844-7537-aaaa-fc5dd35fb547") : alert.id();

        Map<String, Object> payload = Map.of(
                "alertId", alertId,
                "alertName", alert.name(),
                "eventType", eventType.getValue(),
                "eventIds", eventIds,
                "userNames", List.of("test-user"),
                "metadata", List.of(TEST_PAYLOAD.get(eventType)),
                "eventCount", eventIds.size(),
                "aggregationType", "consolidated",
                "message", String.format("Alert '%s': %d %s events aggregated",
                        alert.name(), eventIds.size(), eventType.getValue()));

        return WebhookEvent.<Map<String, Object>>builder()
                .id(eventId)
                .url(alert.webhook().url())
                .eventType(eventType)
                .alertType(Optional.ofNullable(alert.alertType()).orElse(AlertType.GENERAL))
                .alertId(alertId)
                .alertName(StringUtils.isBlank(alert.name()) ? "Test Alert" : alert.name())
                .alertMetadata(Optional.ofNullable(alert.metadata()).orElse(Map.of()))
                .payload(payload)
                .headers(Optional.ofNullable(alert.webhook().headers()).orElse(Map.of()))
                .secret(alert.webhook().secretToken())
                .maxRetries(1)
                .workspaceId(workspaceId)
                .workspaceName("demo_workspace_name")
                .createdAt(Instant.now())
                .build();
    }

    private void deleteBatch(Handle handle, Set<UUID> ids) {
        String workspaceId = requestContext.get().getWorkspaceId();
        AlertDAO alertDAO = handle.attach(AlertDAO.class);
        alertDAO.delete(ids, workspaceId);
    }

    private UUID saveAlert(Alert alert, String workspaceId) {
        return transactionTemplate.inTransaction(WRITE, handle -> saveAlert(handle, alert, workspaceId));
    }

    private UUID saveAlert(Handle handle, Alert alert, String workspaceId) {

        AlertDAO alertDAO = handle.attach(AlertDAO.class);
        alertDAO.save(workspaceId, alert, alert.webhook().id());

        WebhookDAO webhookDAO = handle.attach(WebhookDAO.class);
        webhookDAO.save(workspaceId, alert.webhook());

        // Save triggers and their configs
        if (CollectionUtils.isNotEmpty(alert.triggers())) {
            AlertTriggerDAO alertTriggerDAO = handle.attach(AlertTriggerDAO.class);
            alertTriggerDAO.saveBatch(alert.triggers());

            List<AlertTriggerConfig> triggerConfigs = alert.triggers().stream()
                    .filter(trigger -> CollectionUtils.isNotEmpty(trigger.triggerConfigs()))
                    .flatMap(trigger -> trigger.triggerConfigs().stream())
                    .toList();

            if (CollectionUtils.isNotEmpty(triggerConfigs)) {
                AlertTriggerConfigDAO alertTriggerConfigDAO = handle.attach(AlertTriggerConfigDAO.class);
                alertTriggerConfigDAO.saveBatch(triggerConfigs);
            }
        }

        return alert.id();
    }

    private EntityAlreadyExistsException newAlertConflict() {
        return new EntityAlreadyExistsException(new ErrorMessage(HttpStatus.SC_CONFLICT, ALERT_ALREADY_EXISTS));
    }

    private static void validateGroupIndices(Alert alert) {
        if (alert.triggers() == null) {
            return;
        }
        for (AlertTrigger trigger : alert.triggers()) {
            if (trigger.triggerConfigs() == null) {
                continue;
            }
            for (AlertTriggerConfig config : trigger.triggerConfigs()) {
                Integer groupIndex = config.groupIndex();
                if (groupIndex == null) {
                    continue;
                }
                if (groupIndex < 0) {
                    throw new BadRequestException(
                            "'group_index' must be non-negative, got '%d'".formatted(groupIndex));
                }
                if (config.type() == AlertTriggerConfigType.SCOPE_PROJECT) {
                    throw new BadRequestException(
                            "'group_index' must be null for 'scope:project' trigger configs; it applies as a global precondition, not as part of the boolean expression.");
                }
            }
        }
    }

    // A threshold config with no threshold or no window cannot be evaluated: MetricsAlertJob needs both to
    // build a condition. Such an alert used to persist happily and then fail on every run of the job, so its
    // owner saw an alert that simply never fired. Rejecting it here is the only point the user finds out.
    //
    // Scoped to exactly the configs the job would evaluate, via the same mapping the job uses, so this never
    // rejects a config that is inert anyway (a threshold config left on a non-metrics trigger, say).
    private static void validateThresholdConfigs(Alert alert) {
        if (alert.triggers() == null) {
            return;
        }
        for (AlertTrigger trigger : alert.triggers()) {
            // A null element is a malformed request body, not a server fault: dereferencing it here would
            // answer 5xx for something the caller sent.
            if (trigger == null) {
                throw new BadRequestException("'triggers' must not contain null entries");
            }
            if (trigger.triggerConfigs() == null || trigger.eventType() == null) {
                continue;
            }
            var thresholdType = AlertTriggerConfigType.thresholdTypeFor(trigger.eventType());
            if (thresholdType.isEmpty()) {
                continue;
            }
            for (AlertTriggerConfig config : trigger.triggerConfigs()) {
                if (config == null) {
                    throw new BadRequestException("'trigger_configs' must not contain null entries");
                }
                if (config.type() != thresholdType.get()) {
                    continue;
                }
                // Normalized so the legacy spelling counts, exactly as it does everywhere a config is read.
                Map<String, String> configValue = Optional
                        .ofNullable(AlertTriggerConfig.withNormalizedConfigValue(config.configValue()))
                        .orElseGet(Map::of);
                for (String key : List.of(THRESHOLD_CONFIG_KEY, WINDOW_CONFIG_KEY)) {
                    if (StringUtils.isBlank(configValue.get(key))) {
                        throw new BadRequestException(
                                "Missing config value for key '%s' in trigger config of type '%s'"
                                        .formatted(key, config.type().getValue()));
                    }
                }
                // Present is not the same as usable. A value that does not parse fails inside the job on
                // every run, which is the same silent never-fires this validation exists to prevent.
                validateThreshold(configValue.get(THRESHOLD_CONFIG_KEY), config.type());
                validateWindow(configValue.get(WINDOW_CONFIG_KEY), config.type());
                // Only where the job actually reads the operator. On cost, latency and errors it ignores
                // config_value's operator entirely and always compares GREATER_THAN, so validating it there
                // would 400 released clients over a value that has never had any effect. Same scoping rule
                // as the block comment above: never reject a config that is inert anyway.
                if (OPERATOR_BEARING_EVENT_TYPES.contains(trigger.eventType())) {
                    validateOperator(configValue.get(OPERATOR_CONFIG_KEY), config.type());
                }
            }
        }
    }

    // The event types whose operator MetricsAlertJob reads.
    // Everywhere else it hardcodes GREATER_THAN and never looks at the stored value.
    private static final Set<AlertEventType> OPERATOR_BEARING_EVENT_TYPES = Set.of(
            AlertEventType.TRACE_FEEDBACK_SCORE, AlertEventType.TRACE_THREAD_FEEDBACK_SCORE);

    // Absent is allowed - the job defaults it - but a value that is present and unrecognised is not, for the
    // same reason as the two above: it throws inside the job on every run and the alert never fires. Until
    // this check existed the endpoint took any spelling at all and stored it verbatim.
    //
    // Blank counts as unrecognised, not as absent: normalizedOperator returns null for it, so a stored "  "
    // would reach Operator.fromString on a feedback-score alert and throw there on every run. Rejecting it
    // here is the only point at which its author finds out.
    private static void validateOperator(String operator, AlertTriggerConfigType type) {
        if (operator != null && AlertTriggerConfig.normalizedOperator(operator) == null) {
            throw new BadRequestException(
                    "Config value for key '%s' in trigger config of type '%s' is not a known operator: '%s'"
                            .formatted(OPERATOR_CONFIG_KEY, type.getValue(), operator));
        }
    }

    private static void validateThreshold(String threshold, AlertTriggerConfigType type) {
        try {
            new BigDecimal(threshold.trim());
        } catch (NumberFormatException e) {
            throw new BadRequestException(
                    "Config value for key '%s' in trigger config of type '%s' is not a number: '%s'"
                            .formatted(THRESHOLD_CONFIG_KEY, type.getValue(), threshold));
        }
    }

    private static void validateWindow(String window, AlertTriggerConfigType type) {
        long windowSeconds;
        try {
            windowSeconds = Long.parseLong(window.trim());
        } catch (NumberFormatException e) {
            throw new BadRequestException(
                    "Config value for key '%s' in trigger config of type '%s' is not a number of seconds: '%s'"
                            .formatted(WINDOW_CONFIG_KEY, type.getValue(), window));
        }
        // Positive only. A non-positive window is not an interval at all, so it can never evaluate; a long
        // one merely scans more, which is a cost question rather than a malformed config, and capping it at
        // what the form happens to offer would reject both API clients and existing rows written above it.
        if (windowSeconds <= 0) {
            throw new BadRequestException(
                    "Config value for key '%s' in trigger config of type '%s' must be a positive number of seconds, got '%d'"
                            .formatted(WINDOW_CONFIG_KEY, type.getValue(), windowSeconds));
        }
    }

    private static void validateCustomFields(Alert alert) {
        if (alert.customFields() == null) {
            return;
        }
        List<String> reservedKeys = alert.customFields().keySet().stream()
                .filter(AlertEventBridgePublisher.RESERVED_CUSTOM_FIELD_KEYS::contains)
                .sorted()
                .toList();
        if (!reservedKeys.isEmpty()) {
            throw new BadRequestException(
                    "'custom_fields' keys %s are reserved by the alert event payload, use different keys"
                            .formatted(reservedKeys));
        }
    }

    private static void validateNoProjectScopeConflict(Alert alert) {
        if (alert.projectId() == null || alert.triggers() == null) {
            return;
        }
        boolean hasScopeProjectConfig = alert.triggers().stream()
                .filter(trigger -> trigger.triggerConfigs() != null)
                .flatMap(trigger -> trigger.triggerConfigs().stream())
                .anyMatch(config -> AlertTriggerConfigType.SCOPE_PROJECT.equals(config.type()));
        if (hasScopeProjectConfig) {
            throw new BadRequestException(
                    "Cannot provide both 'project_id' and a 'scope:project' trigger config. Set 'project_id' only — the system creates the scope config automatically.");
        }
    }

    private Alert prepareAlert(Alert alert, String userName, String workspaceId) {

        UUID id = alert.id() == null ? idGenerator.generateId() : alert.id();
        IdGenerator.validateVersion(id, "Alert");
        // projectId is persisted without an existence check here, so enforce v7 to avoid storing an orphan v4.
        idGenerator.validateIdNotInFutureIfPresent(alert.projectId(), "project");

        UUID webhookId = alert.webhook().id() == null ? idGenerator.generateId() : alert.webhook().id();
        IdGenerator.validateVersion(webhookId, "Webhook");

        Webhook webhook = alert.webhook()
                .toBuilder()
                .id(webhookId)
                .name("Webhook for alert " + alert.id()) // Not used by FE
                .createdBy(Optional.ofNullable(alert.createdBy()).orElse(userName))
                .createdAt(alert.createdAt()) // will be null for new alert, and not null for update
                .lastUpdatedBy(userName)
                .build();

        // Prepare triggers with generated IDs
        List<AlertTrigger> preparedTriggers = null;
        if (alert.triggers() != null) {
            preparedTriggers = alert.triggers().stream()
                    .map(trigger -> prepareTrigger(trigger, userName, id, alert))
                    .toList();
        }

        return alert.toBuilder()
                .id(id)
                .enabled(alert.enabled() != null ? alert.enabled() : true) // Set default to true only when not explicitly provided
                .alertType(alert.alertType() != null ? alert.alertType() : AlertType.GENERAL) // Set default to GENERAL when not provided
                .webhook(webhook)
                .triggers(preparedTriggers)
                .createdBy(Optional.ofNullable(alert.createdBy()).orElse(userName))
                .lastUpdatedBy(userName)
                .workspaceId(workspaceId)
                .build();
    }

    private AlertTrigger prepareTrigger(AlertTrigger trigger, String userName, UUID alertId, Alert alert) {
        UUID triggerId = trigger.id() == null ? idGenerator.generateId() : trigger.id();
        IdGenerator.validateVersion(triggerId, "Alert Trigger");

        List<AlertTriggerConfig> preparedConfigs = null;
        if (trigger.triggerConfigs() != null) {
            preparedConfigs = trigger.triggerConfigs().stream()
                    .map(config -> prepareTriggerConfig(config, userName, triggerId, alert))
                    .toList();
        }

        return trigger.toBuilder()
                .id(triggerId)
                .alertId(alertId)
                .triggerConfigs(preparedConfigs)
                .createdBy(Optional.ofNullable(trigger.createdBy()).orElse(userName))
                .createdAt(alert.createdAt()) // will be null for new alert, and not null for update
                .build();
    }

    private AlertTriggerConfig prepareTriggerConfig(AlertTriggerConfig config, String userName, UUID triggerId,
            Alert alert) {
        UUID triggerConfigId = config.id() == null ? idGenerator.generateId() : config.id();
        IdGenerator.validateVersion(triggerConfigId, "Alert Trigger Config");

        return config.toBuilder()
                .id(triggerConfigId)
                // Normalized on the way in as well as on the way out: validation already reads the legacy
                // key, so without this a legacy-only payload passes and is written back unchanged, and the
                // old spelling outlives every row that touches it.
                .configValue(AlertTriggerConfig.withNormalizedConfigValue(config.configValue()))
                .alertTriggerId(triggerId)
                .createdBy(Optional.ofNullable(config.createdBy()).orElse(userName))
                .createdAt(alert.createdAt()) // will be null for new alert, and not null for update
                .lastUpdatedBy(userName)
                .build();
    }

    private static Map<AlertType, WebhookExamples> prepareWebhookPayloadExamples() {
        Map<AlertType, WebhookExamples> result = new HashMap<>();

        Arrays.stream(AlertType.values())
                .forEach(alertType -> {
                    Map<AlertEventType, Object> examples = new HashMap<>();

                    Arrays.stream(AlertEventType.values())
                            .forEach(eventType -> {
                                var alert = DUMMY_ALERT.toBuilder()
                                        .alertType(alertType)
                                        .triggers(List.of(
                                                AlertTrigger.builder()
                                                        .eventType(eventType)
                                                        .build()))
                                        .build();

                                var webhookEvent = deserializeEventPayload(
                                        mapAlertToWebhookEvent(alert, "demo-workspace-id"));
                                examples.put(eventType, webhookEventPayloadPerType(webhookEvent));
                            });

                    result.put(alertType, WebhookExamples.builder()
                            .responseExamples(examples)
                            .build());
                });

        return result;
    }
}

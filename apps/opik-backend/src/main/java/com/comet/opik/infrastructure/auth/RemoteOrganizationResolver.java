package com.comet.opik.infrastructure.auth;

import com.comet.opik.domain.ProjectService;
import com.comet.opik.infrastructure.auth.WorkspaceOrganizationClient.Denied;
import com.comet.opik.infrastructure.auth.WorkspaceOrganizationClient.Found;
import com.comet.opik.infrastructure.auth.WorkspaceOrganizationClient.Lookup;
import com.comet.opik.infrastructure.auth.WorkspaceOrganizationClient.NoOrganization;
import com.comet.opik.infrastructure.db.HasValue;
import com.comet.opik.infrastructure.metrics.ErrorMetricsResolver;
import com.comet.opik.utils.RetryUtils;
import com.google.inject.OutOfScopeException;
import com.google.inject.ProvisionException;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.metrics.LongCounter;
import io.opentelemetry.api.metrics.Meter;
import jakarta.inject.Provider;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.WebApplicationException;
import lombok.Builder;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Optional;

@Slf4j
@RequiredArgsConstructor
class RemoteOrganizationResolver implements OrganizationResolver {

    static final String ADMIN_CHECK = "admin check";
    static final String ORGANIZATION_LOOKUP = "organization lookup";
    static final String UNKNOWN_ORGANIZATION = """
            The organization of this workspace is unknown, so its organization settings can't be changed\
            """;
    static final String NOT_ORGANIZATION_ADMIN = "Only organization admins can change organization settings";
    static final String ADMIN_CHECK_FAILED = """
            Could not check whether you are an organization admin, please try again\
            """;
    static final String ORGANIZATION_LOOKUP_FAILED = """
            Could not find the organization of this workspace, please try again\
            """;

    private static final String METRIC_NAMESPACE = "organization_lookup";
    private static final Duration LOOKUP_POLL_INTERVAL = Duration.ofMillis(50);
    private static final AttributeKey<String> SOURCE_KEY = AttributeKey.stringKey("source");
    private static final AttributeKey<String> RESULT_KEY = AttributeKey.stringKey("result");
    private static final AttributeKey<String> ANSWER_KEY = AttributeKey.stringKey("answer");

    @Getter
    @RequiredArgsConstructor
    private enum AnswerSource implements HasValue {
        FRESH_ENTRY("fresh_entry"),
        STALE_ENTRY("stale_entry"),
        FAILURE_MARKER("failure_marker"),
        COMET("comet");

        private final String value;
    }

    @Getter
    @RequiredArgsConstructor
    private enum CometCallResult implements HasValue {
        SUCCESS("success"),
        ERROR("error");

        private final String value;
    }

    @Builder(toBuilder = true)
    private record Caller(@NonNull String workspaceId, @NonNull String workspaceName,
            @NonNull CometCredentials credentials) {
    }

    private final @NonNull Provider<RequestContext> requestContext;
    private final @NonNull WorkspaceOrganizationClient client;
    private final @NonNull WorkspaceOrganizationCache cache;
    private final boolean organizationIdLookupEnabled;
    private final Meter meter = GlobalOpenTelemetry.getMeter(METRIC_NAMESPACE);
    private final LongCounter answers = meter.counterBuilder("%s_answers_total".formatted(METRIC_NAMESPACE))
            .setDescription("""
                    Organization answers for requests with Comet credentials, by workspace and source: fresh_entry, \
                    stale_entry (served while another request refreshes it), failure_marker (none until the retry \
                    window ends) or comet (waited for a lookup, its own or another request's)""")
            .build();
    private final LongCounter cometCalls = meter.counterBuilder("%s_comet_calls_total".formatted(METRIC_NAMESPACE))
            .setDescription("""
                    Organization lookups sent to Comet, by workspace and result: success with its answer \
                    (found / no_organization / denied), or error with its error_type""")
            .build();

    @Override
    public Mono<String> organizationId() {
        return organizationIdOrError().onErrorResume(alreadyLogged -> Mono.empty());
    }

    @Override
    public Mono<String> organizationIdOrError() {
        return Mono.deferContextual(ctx -> {
            Optional<String> carried = ctx.getOrEmpty(RequestContext.ORGANIZATION_ID);
            if (carried.isPresent()) {
                return Mono.just(carried.get());
            }
            Optional<String> workspaceId = ctx.<String>getOrEmpty(RequestContext.WORKSPACE_ID)
                    .filter(StringUtils::isNotBlank);
            if (!organizationIdLookupEnabled || workspaceId.isEmpty()) {
                return Mono.empty();
            }
            String workspaceName = ctx.getOrDefault(RequestContext.WORKSPACE_NAME, null);
            return ctx.<CometCredentials>getOrEmpty(RequestContext.COMET_CREDENTIALS)
                    .filter(credentials -> isCometWorkspace(workspaceName))
                    .map(credentials -> resolve(Caller.builder()
                            .workspaceId(workspaceId.get())
                            .workspaceName(workspaceName)
                            .credentials(credentials)
                            .build()))
                    .orElseGet(() -> cache.organizationId(workspaceId.get()));
        }).filter(RemoteOrganizationResolver::isNotDefaultOrganization);
    }

    @Override
    public Mono<String> fetchOrganizationId() {
        return Mono.deferContextual(ctx -> {
            String workspaceId = ctx.getOrDefault(RequestContext.WORKSPACE_ID, null);
            String workspaceName = ctx.getOrDefault(RequestContext.WORKSPACE_NAME, null);
            Optional<CometCredentials> credentials = ctx.<CometCredentials>getOrEmpty(RequestContext.COMET_CREDENTIALS)
                    .filter(present -> organizationIdLookupEnabled
                            && StringUtils.isNotBlank(workspaceId)
                            && isCometWorkspace(workspaceName));
            if (credentials.isEmpty()) {
                return organizationId();
            }
            return client.fetch(credentials.get(), workspaceName)
                    .onErrorMap(error -> {
                        logCometFailed(ORGANIZATION_LOOKUP, workspaceId, error);
                        return new ServiceUnavailableException(ORGANIZATION_LOOKUP_FAILED);
                    })
                    .flatMap(lookup -> remember(workspaceId, lookup).thenReturn(lookup))
                    .flatMap(RemoteOrganizationResolver::organizationOf)
                    .filter(RemoteOrganizationResolver::isNotDefaultOrganization);
        });
    }

    @Override
    public Mono<String> requireOrganizationAdmin() {
        return Mono.defer(() -> {
            var caller = currentRequest()
                    .filter(context -> context.getCometCredentials() != null)
                    .filter(context -> StringUtils.isNoneBlank(context.getWorkspaceId(), context.getWorkspaceName()));
            if (caller.isEmpty()) {
                return Mono.error(() -> new ForbiddenException(UNKNOWN_ORGANIZATION));
            }
            var context = caller.get();
            return client.fetch(context.getCometCredentials(), context.getWorkspaceName())
                    .onErrorMap(error -> {
                        logCometFailed(ADMIN_CHECK, context.getWorkspaceId(), error);
                        return new ServiceUnavailableException(ADMIN_CHECK_FAILED);
                    })
                    .flatMap(lookup -> remember(context.getWorkspaceId(), lookup).thenReturn(lookup))
                    .flatMap(lookup -> switch (lookup) {
                        case Found found when found.isOrganizationAdmin() -> Mono.just(found.organizationId());
                        case Found found -> Mono.error(new ForbiddenException(NOT_ORGANIZATION_ADMIN));
                        case NoOrganization noOrganization ->
                            Mono.error(new ForbiddenException(UNKNOWN_ORGANIZATION));
                        case Denied denied -> Mono.error(new ForbiddenException(UNKNOWN_ORGANIZATION));
                    });
        });
    }

    private Mono<String> resolve(Caller caller) {
        return cache.find(caller.workspaceId())
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(cached -> cached
                        .map(entry -> fromCache(entry, caller))
                        .orElseGet(() -> lookUp(caller)))
                .doOnError(error -> !(error instanceof ServiceUnavailableException),
                        error -> log.warn("Could not resolve the organization, workspace '{}'", caller.workspaceId(),
                                error));
    }

    private Mono<String> fromCache(WorkspaceOrganizationCache.Entry entry, Caller caller) {
        if (entry.isFresh(cache.now())) {
            countAnswer(caller, AnswerSource.FRESH_ENTRY);
            return Mono.justOrEmpty(entry.organizationId());
        }
        return cache.startLookup(caller.workspaceId())
                .onErrorResume(error -> {
                    log.warn("Could not start the organization refresh, workspace '{}'", caller.workspaceId(), error);
                    return Mono.just(false);
                })
                .flatMap(started -> started ? refresh(entry, caller) : servedStale(entry, caller));
    }

    private Mono<String> servedStale(WorkspaceOrganizationCache.Entry entry, Caller caller) {
        countAnswer(caller, AnswerSource.STALE_ENTRY);
        return Mono.justOrEmpty(entry.organizationId());
    }

    /**
     * Only the request that started the refresh waits for Comet; until it ends, the others get the stale answer. A
     * failed or denied refresh keeps that answer too: a failure moves the next refresh on, and Comet denies a caller,
     * not a workspace, so the next stale request asks again with its own credentials.
     */
    private Mono<String> refresh(WorkspaceOrganizationCache.Entry entry, Caller caller) {
        countAnswer(caller, AnswerSource.COMET);
        var stale = Mono.justOrEmpty(entry.organizationId());
        return askOnce(caller, ask(caller)
                .flatMap(lookup -> lookup instanceof Denied ? stale : organizationOf(lookup))
                .onErrorResume(ServiceUnavailableException.class, alreadyLogged -> stale));
    }

    /**
     * Runs the lookup this request started and ends it, so the next one can start. One cut short, mostly by a caller
     * that stopped waiting on a slow Comet, counts as a Comet failure: otherwise every next request would wait on
     * Comet and be cut short the same way.
     */
    private Mono<String> askOnce(Caller caller, Mono<String> lookup) {
        return Mono.usingWhen(Mono.just(caller.workspaceId()),
                workspaceId -> lookup,
                this::endLookup,
                (workspaceId, error) -> endLookup(workspaceId),
                workspaceId -> delayNextLookup(workspaceId, cache.retryLater(workspaceId))
                        .then(endLookup(workspaceId)));
    }

    private Mono<String> lookUp(Caller caller) {
        return cache.failedRecently(caller.workspaceId())
                .flatMap(failed -> {
                    countAnswer(caller, failed ? AnswerSource.FAILURE_MARKER : AnswerSource.COMET);
                    return failed ? Mono.<String>error(RemoteOrganizationResolver::lookupFailed) : askOrWait(caller);
                });
    }

    // With nothing cached there's no answer to serve meanwhile, so the other requests wait for the one asking Comet
    // and read its answer from Redis, instead of each asking Comet too.
    private Mono<String> askOrWait(Caller caller) {
        return cache.startLookup(caller.workspaceId())
                .onErrorResume(error -> {
                    log.warn("Could not start the organization lookup, workspace '{}'", caller.workspaceId(), error);
                    return Mono.just(true);
                })
                .flatMap(started -> started
                        ? askOnce(caller, ask(caller).flatMap(RemoteOrganizationResolver::organizationOf))
                        : waitForLookup(caller));
    }

    /**
     * Polls Redis until the running lookup saves an answer. When it ends without one, the failure marker it left
     * answers; otherwise it was denied, or one call failed, and each waiting request asks Comet itself rather than
     * queue behind the next.
     */
    private Mono<String> waitForLookup(Caller caller) {
        return Mono.delay(LOOKUP_POLL_INTERVAL)
                .then(cache.find(caller.workspaceId()).map(Optional::of).defaultIfEmpty(Optional.empty()))
                .flatMap(saved -> saved.isPresent()
                        ? Mono.justOrEmpty(saved.get().organizationId())
                        : cache.isLookupRunning(caller.workspaceId())
                                .flatMap(running -> running ? waitForLookup(caller) : afterLookupEnded(caller)));
    }

    private Mono<String> afterLookupEnded(Caller caller) {
        return cache.failedRecently(caller.workspaceId())
                .flatMap(failed -> failed
                        ? Mono.<String>error(RemoteOrganizationResolver::lookupFailed)
                        : ask(caller).flatMap(RemoteOrganizationResolver::organizationOf));
    }

    private Mono<Void> endLookup(String workspaceId) {
        return cache.endLookup(workspaceId).onErrorResume(error -> {
            log.warn("Could not end the organization lookup, workspace '{}'", workspaceId, error);
            return Mono.empty();
        });
    }

    private Mono<Void> delayNextLookup(String workspaceId, Mono<Void> delay) {
        return delay.onErrorResume(error -> {
            log.warn("Could not delay the next Comet call, workspace '{}'", workspaceId, error);
            return Mono.empty();
        });
    }

    private Mono<Lookup> ask(Caller caller) {
        return client.fetch(caller.credentials(), caller.workspaceName())
                .doOnNext(lookup -> countCometAnswer(caller, lookup))
                .flatMap(lookup -> remember(caller.workspaceId(), lookup).thenReturn(lookup))
                .onErrorResume(cometFailed -> {
                    logCometFailed(ORGANIZATION_LOOKUP, caller.workspaceId(), cometFailed);
                    countCometError(caller, cometFailed);
                    var delay = WorkspaceOrganizationClient.isCometDown(cometFailed)
                            ? cache.retryLater(caller.workspaceId())
                            : cache.refreshLater(caller.workspaceId());
                    return delayNextLookup(caller.workspaceId(), delay)
                            .then(Mono.error(RemoteOrganizationResolver::lookupFailed));
                });
    }

    private void countAnswer(Caller caller, AnswerSource source) {
        answers.add(1, workspaceAttributes(caller).put(SOURCE_KEY, source.getValue()).build());
    }

    private void countCometAnswer(Caller caller, Lookup lookup) {
        var answer = switch (lookup) {
            case Found found -> "found";
            case NoOrganization noOrganization -> "no_organization";
            case Denied denied -> "denied";
        };
        cometCalls.add(1, workspaceAttributes(caller)
                .put(RESULT_KEY, CometCallResult.SUCCESS.getValue())
                .put(ANSWER_KEY, answer)
                .build());
    }

    private void countCometError(Caller caller, Throwable error) {
        cometCalls.add(1, workspaceAttributes(caller)
                .put(RESULT_KEY, CometCallResult.ERROR.getValue())
                .put(ErrorMetricsResolver.ERROR_TYPE_KEY, ErrorMetricsResolver.errorType(error))
                .build());
    }

    private static AttributesBuilder workspaceAttributes(Caller caller) {
        return Attributes.builder()
                .put(ErrorMetricsResolver.WORKSPACE_ID_KEY, caller.workspaceId())
                .put(ErrorMetricsResolver.WORKSPACE_NAME_KEY, caller.workspaceName());
    }

    private static ServiceUnavailableException lookupFailed() {
        return new ServiceUnavailableException(ORGANIZATION_LOOKUP_FAILED);
    }

    private static boolean isCometWorkspace(String workspaceName) {
        return StringUtils.isNotBlank(workspaceName)
                && !ProjectService.DEFAULT_WORKSPACE_NAME.equalsIgnoreCase(workspaceName);
    }

    private static boolean isNotDefaultOrganization(String organizationId) {
        return !ProjectService.DEFAULT_ORGANIZATION_ID.equals(organizationId);
    }

    private static Mono<String> organizationOf(Lookup lookup) {
        return lookup instanceof Found found ? Mono.just(found.organizationId()) : Mono.empty();
    }

    /**
     * Logs a failed Comet call as one line. Comet being down or answering an error is a known failure with its own
     * handling, so its stack trace is only noise; anything else keeps it.
     */
    private static void logCometFailed(String operation, String workspaceId, Throwable error) {
        Integer status = switch (error) {
            case WebApplicationException unexpected -> unexpected.getResponse().getStatus();
            case RetryUtils.RetryableHttpException retryable -> retryable.getStatusCode();
            default -> null;
        };
        if (status != null) {
            log.error("Comet organization call failed, operation '{}', workspace '{}', error type '{}', status '{}'",
                    operation, workspaceId, error.getClass().getSimpleName(), status);
        } else if (error instanceof ProcessingException) {
            log.error("Comet organization call failed, operation '{}', workspace '{}', error type '{}'",
                    operation, workspaceId, error.getClass().getSimpleName());
        } else {
            log.error("Comet organization call failed, operation '{}', workspace '{}'", operation, workspaceId, error);
        }
    }

    private Mono<Void> remember(String workspaceId, Lookup lookup) {
        var save = switch (lookup) {
            case Found found -> cache.save(workspaceId, found.organizationId());
            case NoOrganization noOrganization -> cache.save(workspaceId, null);
            case Denied denied -> Mono.<Void>empty();
        };
        return save.onErrorResume(error -> {
            log.warn("Could not cache the organization, workspace '{}'", workspaceId, error);
            return Mono.empty();
        });
    }

    private Optional<RequestContext> currentRequest() {
        try {
            return Optional.of(requestContext.get());
        } catch (OutOfScopeException | ProvisionException notInARequest) {
            log.warn("Organization admin check outside a request, so there is no caller to check", notInARequest);
            return Optional.empty();
        }
    }
}

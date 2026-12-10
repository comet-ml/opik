package com.comet.opik.infrastructure.auth;

import com.comet.opik.utils.AsyncUtils;
import jakarta.ws.rs.ProcessingException;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.client.RedisException;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import reactor.util.context.Context;

import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RemoteOrganizationResolverFallbacksTest {

    private final WorkspaceOrganizationClient client = mock(WorkspaceOrganizationClient.class);
    private final WorkspaceOrganizationCache cache = mock(WorkspaceOrganizationCache.class);
    private final String userName = RandomStringUtils.secure().nextAlphanumeric(10);
    private final String workspaceId = UUID.randomUUID().toString();
    private final String workspaceName = "workspace-" + UUID.randomUUID();
    private final String organizationId = UUID.randomUUID().toString();
    private final Instant now = Instant.now();

    private RequestContext requestContext = request(CometCredentials.apiKey(UUID.randomUUID().toString()));

    @BeforeEach
    void setUp() {
        when(cache.now()).thenReturn(now);
        when(cache.failedRecently(workspaceId)).thenReturn(Mono.just(false));
        when(cache.retryLater(workspaceId)).thenReturn(Mono.empty());
        when(cache.refreshLater(workspaceId)).thenReturn(Mono.empty());
        when(cache.startLookup(workspaceId)).thenReturn(Mono.just(true));
        when(cache.endLookup(workspaceId)).thenReturn(Mono.empty());
        when(client.fetch(any(), any())).thenReturn(Mono.error(new ProcessingException("Comet is down")));
    }

    private RequestContext request(CometCredentials credentials) {
        return RequestContext.builder()
                .userName(userName)
                .workspaceId(workspaceId)
                .workspaceName(workspaceName)
                .cometCredentials(credentials)
                .build();
    }

    private RemoteOrganizationResolver resolver(boolean lookupEnabled) {
        return new RemoteOrganizationResolver(() -> requestContext, client, cache, lookupEnabled);
    }

    private <T> Mono<T> inRequest(Mono<T> mono) {
        return mono.contextWrite(ctx -> AsyncUtils.setRequestContext(ctx, requestContext));
    }

    private <T> Mono<T> inJob(Mono<T> mono) {
        return mono.contextWrite(Context.of(RequestContext.USER_NAME, userName, RequestContext.WORKSPACE_ID,
                workspaceId));
    }

    private WorkspaceOrganizationCache.Entry staleEntry(String cachedOrganizationId) {
        return WorkspaceOrganizationCache.Entry.builder()
                .organizationId(cachedOrganizationId)
                .refreshAfter(now.minusSeconds(1))
                .build();
    }

    @Test
    void organizationIdOrErrorWhenCometFailsServesTheStaleOrganization() {
        when(cache.find(workspaceId)).thenReturn(Mono.just(staleEntry(organizationId)));

        StepVerifier.create(inRequest(resolver(true).organizationIdOrError()))
                .expectNext(organizationId)
                .verifyComplete();
    }

    @Test
    void organizationIdOrErrorWhenCometFailsServesAStaleNoOrganization() {
        when(cache.find(workspaceId)).thenReturn(Mono.just(staleEntry(null)));

        StepVerifier.create(inRequest(resolver(true).organizationIdOrError()))
                .verifyComplete();
    }

    @Test
    void organizationIdOrErrorWhileAnotherRequestRefreshesServesTheStaleOrganizationWithoutAskingComet() {
        when(cache.find(workspaceId)).thenReturn(Mono.just(staleEntry(organizationId)));
        when(cache.startLookup(workspaceId)).thenReturn(Mono.just(false));

        StepVerifier.create(inRequest(resolver(true).organizationIdOrError()))
                .expectNext(organizationId)
                .verifyComplete();
        verifyNoInteractions(client);
    }

    @Test
    void organizationIdOrErrorWhenRedisCannotStartTheRefreshServesTheStaleOrganization() {
        when(cache.find(workspaceId)).thenReturn(Mono.just(staleEntry(organizationId)));
        when(cache.startLookup(workspaceId)).thenReturn(Mono.error(new RedisException("Redis is down")));

        StepVerifier.create(inRequest(resolver(true).organizationIdOrError()))
                .expectNext(organizationId)
                .verifyComplete();
        verifyNoInteractions(client);
    }

    @Test
    void organizationIdOrErrorWhenRedisCannotEndTheRefreshStillAnswers() {
        var movedOrganizationId = UUID.randomUUID().toString();
        when(cache.find(workspaceId)).thenReturn(Mono.just(staleEntry(organizationId)));
        when(cache.save(workspaceId, movedOrganizationId)).thenReturn(Mono.empty());
        when(cache.endLookup(workspaceId)).thenReturn(Mono.error(new RedisException("Redis is down")));
        when(client.fetch(any(), any())).thenReturn(Mono.just(new WorkspaceOrganizationClient.Found(
                movedOrganizationId, false)));

        StepVerifier.create(inRequest(resolver(true).organizationIdOrError()))
                .expectNext(movedOrganizationId)
                .verifyComplete();
    }

    @Test
    void organizationIdOrErrorWhenRedisCannotStartTheLookupAsksCometItself() {
        when(cache.find(workspaceId)).thenReturn(Mono.empty());
        when(cache.save(workspaceId, organizationId)).thenReturn(Mono.empty());
        when(cache.startLookup(workspaceId)).thenReturn(Mono.error(new RedisException("Redis is down")));
        when(client.fetch(any(), any())).thenReturn(Mono.just(new WorkspaceOrganizationClient.Found(
                organizationId, false)));

        StepVerifier.create(inRequest(resolver(true).organizationIdOrError()))
                .expectNext(organizationId)
                .verifyComplete();
    }

    @Test
    void organizationIdOrErrorWhenARequestCannotReadTheCacheFailsWhereOrganizationIdIsEmpty() {
        when(cache.find(workspaceId)).thenReturn(Mono.error(new RedisException("Redis is down")));
        var resolver = resolver(true);

        StepVerifier.create(inRequest(resolver.organizationIdOrError()))
                .expectErrorMessage("Redis is down")
                .verify();
        StepVerifier.create(inRequest(resolver.organizationId()))
                .verifyComplete();
    }

    @Test
    void organizationIdOrErrorWhenAJobCannotReadTheCacheFailsWhereOrganizationIdIsEmpty() {
        when(cache.organizationId(workspaceId)).thenReturn(Mono.error(new RedisException("Redis is down")));
        var resolver = resolver(true);

        StepVerifier.create(inJob(resolver.organizationIdOrError()))
                .expectErrorMessage("Redis is down")
                .verify();
        StepVerifier.create(inJob(resolver.organizationId()))
                .verifyComplete();
    }

    @Test
    void fetchOrganizationIdWithoutCometCredentialsOnlyReadsTheCache() {
        requestContext = request(null);
        when(cache.organizationId(workspaceId)).thenReturn(Mono.just(organizationId));

        StepVerifier.create(inRequest(resolver(true).fetchOrganizationId()))
                .expectNext(organizationId)
                .verifyComplete();
        verifyNoInteractions(client);
    }

    @Test
    void fetchOrganizationIdWithTheLookupOffAsksNobody() {
        StepVerifier.create(inRequest(resolver(false).fetchOrganizationId()))
                .verifyComplete();
        verifyNoInteractions(client);
    }
}

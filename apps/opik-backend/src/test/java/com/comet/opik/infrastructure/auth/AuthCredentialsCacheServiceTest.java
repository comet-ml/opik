package com.comet.opik.infrastructure.auth;

import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.infrastructure.RedisConfig;
import com.comet.opik.infrastructure.usagelimit.Quota;
import com.comet.opik.podam.PodamFactoryUtils;
import com.google.common.base.Throwables;
import com.redis.testcontainers.RedisContainer;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.ListUtils;
import org.apache.commons.lang3.RandomStringUtils;
import org.assertj.core.api.ThrowingConsumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.redisson.Redisson;
import org.redisson.api.RBatchReactive;
import org.redisson.api.RBucketsReactive;
import org.redisson.api.RedissonClient;
import org.redisson.api.RedissonReactiveClient;
import org.redisson.client.RedisTimeoutException;
import org.redisson.client.codec.StringCodec;
import org.testcontainers.lifecycle.Startables;
import reactor.core.publisher.Mono;
import uk.co.jemos.podam.api.PodamFactory;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import static com.comet.opik.infrastructure.auth.CredentialType.API_KEY;
import static com.comet.opik.infrastructure.auth.CredentialType.CIPX_DEVICE_TOKEN;
import static org.apache.commons.codec.digest.DigestUtils.sha256Hex;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class AuthCredentialsCacheServiceTest {

    private static final int CACHE_TTL_IN_SECONDS = 60;

    private final AuthCredentialsCacheService cacheService;
    private final RedissonClient redissonClient;
    private final RedissonReactiveClient redisClient;

    private final PodamFactory podamFactory = PodamFactoryUtils.newPodamFactory();

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();

    {
        Startables.deepStart(REDIS).join();
        RedisConfig redisConfig = new RedisConfig();
        redisConfig.setSingleNodeUrl(REDIS.getRedisURI());
        redissonClient = Redisson.create(redisConfig.build());
        redisClient = redissonClient.reactive();
        cacheService = new AuthCredentialsCacheService(redisClient, CACHE_TTL_IN_SECONDS);
    }

    @AfterAll
    void tearDownAll() {
        // Shut down the owning RedissonClient (RedissonReactiveClient#shutdown() is deprecated);
        // the reactive client is just a view over it.
        redissonClient.shutdown();
    }

    @ParameterizedTest
    @MethodSource
    void testCacheAndRetrieveQuotas(List<Quota> quotas) {
        String apiKey = getRandomId();
        String workspaceName = getRandomId();
        String userName = getRandomId();
        String workspaceId = getRandomId();
        String resolvedWorkspaceName = getRandomId();

        List<String> requiredPermissions = List.of();
        assertThat(cacheService.resolve(API_KEY, apiKey, workspaceName, requiredPermissions)
                .isEmpty())
                .isTrue();

        cacheService.cache(API_KEY, apiKey, workspaceName, requiredPermissions,
                CacheService.AuthCredentials.builder()
                        .userName(userName).workspaceId(workspaceId)
                        .workspaceName(resolvedWorkspaceName).quotas(quotas).build());

        Optional<CacheService.AuthCredentials> credentials = cacheService
                .resolve(API_KEY, apiKey, workspaceName, requiredPermissions);

        assertThat(credentials.isEmpty()).isFalse();
        assertThat(credentials.get().userName()).isEqualTo(userName);
        assertThat(credentials.get().workspaceId()).isEqualTo(workspaceId);
        assertThat(credentials.get().workspaceName()).isEqualTo(resolvedWorkspaceName);
        assertThat(credentials.get().quotas()).isEqualTo(ListUtils.emptyIfNull(quotas));
        assertThat(cacheService.isFreePlan(workspaceId)).isEqualTo(CollectionUtils.isNotEmpty(quotas));
    }

    @Test
    void isFreePlan__whenTheWorkspaceNoLongerHasQuotas__thenFalse() {
        var credentials = CacheService.AuthCredentials.builder()
                .userName(getRandomId())
                .workspaceId(getRandomId())
                .quotas(List.of(podamFactory.manufacturePojo(Quota.class)))
                .build();
        cacheService.cache(API_KEY, getRandomId(), getRandomId(), List.of(), credentials);
        assertThat(cacheService.isFreePlan(credentials.workspaceId())).isTrue();

        cacheService.cache(API_KEY, getRandomId(), getRandomId(), List.of(),
                credentials.toBuilder().quotas(List.of()).build());

        assertThat(cacheService.isFreePlan(credentials.workspaceId())).isFalse();
    }

    Stream<Arguments> testCacheAndRetrieveQuotas() {
        return Stream.of(
                arguments(named("null quotas", null)),
                arguments(named("empty quotas", List.of())),
                arguments(named("valid quotas", List.of(Quota.builder()
                        .type(Quota.QuotaType.OPIK_SPAN_COUNT)
                        .limit(25_000)
                        .used(24_999)
                        .build()))));
    }

    @Test
    void testMultiplePermissionsRequireAllPermissionKeysPresentInCache() {
        String apiKey = getRandomId();
        String workspaceName = getRandomId();
        String userName = getRandomId();
        String workspaceId = getRandomId();
        List<String> requiredPermissions = List.of(WorkspaceUserPermission.DASHBOARD_VIEW.getValue(),
                WorkspaceUserPermission.TRACE_SPAN_THREAD_LOG.getValue());

        cacheService.cache(API_KEY, apiKey, workspaceName, requiredPermissions,
                CacheService.AuthCredentials.builder()
                        .userName(userName).workspaceId(workspaceId)
                        .workspaceName(workspaceName).build());

        resolveAndAssertOnValidCache(apiKey, workspaceName, requiredPermissions, userName, workspaceId);
    }

    @Test
    void testMultiplePermissionsMissWhenAnyPermissionKeyMissing() {
        String apiKey = getRandomId();
        String workspaceName = getRandomId();
        String userName = getRandomId();
        String workspaceId = getRandomId();

        List<String> cachedPermissions = List.of(WorkspaceUserPermission.DASHBOARD_VIEW.getValue());
        List<String> resolvedPermissions = List.of(WorkspaceUserPermission.DASHBOARD_VIEW.getValue(),
                WorkspaceUserPermission.TRACE_SPAN_THREAD_LOG.getValue());

        cacheService.cache(API_KEY, apiKey, workspaceName, cachedPermissions,
                CacheService.AuthCredentials.builder()
                        .userName(userName).workspaceId(workspaceId)
                        .workspaceName(workspaceName).build());
        var resolved = cacheService.resolve(API_KEY, apiKey, workspaceName,
                resolvedPermissions);

        assertThat(resolved).isEmpty();
    }

    @Test
    void testNoRequiredPermissions() {
        String apiKey = getRandomId();
        String workspaceName = getRandomId();
        String userName = getRandomId();
        String workspaceId = getRandomId();

        var resolved = cacheService.resolve(API_KEY, apiKey, workspaceName, null);
        assertThat(resolved).isEmpty();

        cacheService.cache(API_KEY, apiKey, workspaceName, null,
                CacheService.AuthCredentials.builder()
                        .userName(userName).workspaceId(workspaceId)
                        .workspaceName(workspaceName).build());

        resolveAndAssertOnValidCache(apiKey, workspaceName, null, userName, workspaceId);
    }

    @Test
    void multiplePermissionsWithSharedWorkspaceMetadataReturnsCachedCredentials() {
        String apiKey = getRandomId();
        String workspaceName = getRandomId();
        String workspaceId = getRandomId();
        String userName = getRandomId();
        List<String> bothPermissions = List.of(WorkspaceUserPermission.DASHBOARD_VIEW.getValue(),
                WorkspaceUserPermission.TRACE_SPAN_THREAD_LOG.getValue());

        cacheService.cache(API_KEY, apiKey, workspaceName, List.of(WorkspaceUserPermission.DASHBOARD_VIEW.getValue()),
                CacheService.AuthCredentials.builder()
                        .userName(userName).workspaceId(workspaceId)
                        .workspaceName(workspaceName).build());
        cacheService.cache(API_KEY, apiKey, workspaceName,
                List.of(WorkspaceUserPermission.TRACE_SPAN_THREAD_LOG.getValue()),
                CacheService.AuthCredentials.builder()
                        .userName(userName).workspaceId(workspaceId)
                        .workspaceName(workspaceName).build());

        resolveAndAssertOnValidCache(apiKey, workspaceName, bothPermissions, userName, workspaceId);
    }

    @Test
    void permissionsRequireBothPermissionAndWorkspaceEntries() {
        String apiKey = getRandomId();
        String workspaceName = getRandomId();
        String userName = getRandomId();
        String workspaceId = getRandomId();
        List<String> permissions = List.of(WorkspaceUserPermission.DASHBOARD_VIEW.getValue());

        cacheService.cache(API_KEY, apiKey, workspaceName, permissions,
                CacheService.AuthCredentials.builder()
                        .userName(userName).workspaceId(workspaceId)
                        .workspaceName(workspaceName).build());
        resolveAndAssertOnValidCache(apiKey, workspaceName, permissions, userName, workspaceId);

        var resolvedWithDifferentApiKey = cacheService.resolve(
                API_KEY, getRandomId(), workspaceName, permissions);
        assertThat(resolvedWithDifferentApiKey).isEmpty();
    }

    @Test
    void workspaceEntryWorksWithoutPermissions() {
        String apiKey = getRandomId();
        String workspaceName = getRandomId();
        String userName = getRandomId();
        String workspaceId = getRandomId();
        String resolvedWorkspaceName = getRandomId();

        cacheService.cache(API_KEY, apiKey, workspaceName, null,
                CacheService.AuthCredentials.builder()
                        .userName(userName).workspaceId(workspaceId)
                        .workspaceName(resolvedWorkspaceName).build());

        var resolved = cacheService.resolve(API_KEY, apiKey, workspaceName, null);
        assertThat(resolved).isPresent();
        assertThat(resolved.get().userName()).isEqualTo(userName);
        assertThat(resolved.get().workspaceId()).isEqualTo(workspaceId);
        assertThat(resolved.get().workspaceName()).isEqualTo(resolvedWorkspaceName);

        var resolvedWithEmptyList = cacheService.resolve(API_KEY, apiKey, workspaceName,
                List.of());
        assertThat(resolvedWithEmptyList).isPresent();
        assertThat(resolvedWithEmptyList.get().userName()).isEqualTo(userName);
    }

    private void resolveAndAssertOnValidCache(String apiKey, String workspaceName, List<String> bothPermissions,
            String expectedUserName, String expectedWorkspaceId) {
        var resolved = cacheService.resolve(API_KEY, apiKey, workspaceName, bothPermissions);

        assertThat(resolved).isPresent();
        assertThat(resolved.get().userName()).isEqualTo(expectedUserName);
        assertThat(resolved.get().workspaceId()).isEqualTo(expectedWorkspaceId);
    }

    private String getRandomId() {
        return RandomStringUtils.secure().nextAlphanumeric(32);
    }

    @ParameterizedTest
    @MethodSource
    void cacheAndRetrievePermissions(List<String> permissions) {
        String apiKey = getRandomId();
        String workspaceName = getRandomId();

        // Without this round-trip the permissions are lost on every cache hit, so a caller holding
        // original_data_view would be treated as unpermitted for the length of the cache TTL.
        cacheService.cache(API_KEY, apiKey, workspaceName, List.of(),
                CacheService.AuthCredentials.builder()
                        .userName(getRandomId()).workspaceId(getRandomId())
                        .workspaceName(getRandomId()).permissions(permissions).build());

        Optional<CacheService.AuthCredentials> credentials = cacheService
                .resolve(API_KEY, apiKey, workspaceName, List.of());

        assertThat(credentials).isPresent();
        assertThat(credentials.get().permissions()).isEqualTo(ListUtils.emptyIfNull(permissions));
    }

    @ParameterizedTest
    @MethodSource
    void cacheAndRetrieveDeviceId(String deviceId, String expected) {
        String token = getRandomId();
        String workspaceName = getRandomId();

        // A CIPX device token shares this cache, so without the round-trip the device would be lost on every
        // cache hit and the identity rows written during the TTL would carry no machine.
        cacheService.cache(CIPX_DEVICE_TOKEN, token, workspaceName, List.of(),
                CacheService.AuthCredentials.builder()
                        .userName(getRandomId()).workspaceId(getRandomId())
                        .workspaceName(getRandomId()).deviceId(deviceId).build());

        Optional<CacheService.AuthCredentials> credentials = cacheService
                .resolve(CIPX_DEVICE_TOKEN, token, workspaceName, List.of());

        assertThat(credentials).isPresent();
        assertThat(credentials.get().deviceId()).isEqualTo(expected);
    }

    Stream<Arguments> cacheAndRetrieveDeviceId() {
        // One value used as both the argument and the expectation, so the two cannot drift apart.
        String deviceId = UUID.randomUUID().toString();
        return Stream.of(
                arguments(named("a device id", deviceId), deviceId),
                // Every non-device credential, which must read back as no device rather than as a blank one.
                arguments(named("no device id", null), null));
    }

    Stream<Arguments> cacheAndRetrievePermissions() {
        return Stream.of(
                arguments(named("null permissions", null)),
                arguments(named("no permissions", List.of())),
                arguments(named("the original-data permission", List.of("original_data_view"))),
                arguments(named("several permissions",
                        List.of("original_data_view", "project_data_view", "dataset_view"))));
    }

    @Test
    void cache__whenEntriesAreWritten__thenKeysHoldTheDigestAndEveryKeyExpires() {
        String apiKey = getRandomId();
        String token = getRandomId();
        String workspaceName = getRandomId();
        var credentials = CacheService.AuthCredentials.builder()
                .userName(getRandomId()).workspaceId(getRandomId()).build();

        cacheService.cache(API_KEY, apiKey, workspaceName, List.of("dashboard_view", "trace_delete"),
                credentials);
        cacheService.cache(CIPX_DEVICE_TOKEN, token, workspaceName, List.of(), credentials);

        List<String> keys = redissonClient.getKeys().getKeysStream()
                .filter(key -> key.endsWith(workspaceName))
                .toList();
        assertThat(keys).containsExactlyInAnyOrder(
                "authV4:ws:apikey:%s:%s".formatted(sha256Hex(apiKey), workspaceName),
                "authV4:perm:apikey:%s:dashboard_view:%s".formatted(sha256Hex(apiKey), workspaceName),
                "authV4:perm:apikey:%s:trace_delete:%s".formatted(sha256Hex(apiKey), workspaceName),
                "authV4:ws:cipx:%s:%s".formatted(sha256Hex(token), workspaceName));
        assertThat(keys).noneMatch(key -> key.contains(apiKey) || key.contains(token));
        assertThat(keys).allSatisfy(key -> assertThat(redissonClient.getBucket(key).remainTimeToLive())
                .isBetween(1L, CACHE_TTL_IN_SECONDS * 1000L));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void resolve__whenAnyKeyComponentDiffers__thenMiss(
            String difference,
            CredentialType cachedType, String cachedCredential, String cachedWorkspaceName,
            List<String> cachedPermissions,
            CredentialType type, String credential, String workspaceName, List<String> permissions) {
        cacheService.cache(cachedType, cachedCredential, cachedWorkspaceName, cachedPermissions,
                CacheService.AuthCredentials.builder()
                        .userName(getRandomId()).workspaceId(getRandomId()).build());
        assertThat(cacheService.resolve(cachedType, cachedCredential, cachedWorkspaceName, cachedPermissions))
                .isPresent();

        assertThat(cacheService.resolve(type, credential, workspaceName, permissions)).isEmpty();
    }

    Stream<Arguments> resolve__whenAnyKeyComponentDiffers__thenMiss() {
        List<String> none = List.of();
        List<String> dashboardView = List.of("dashboard_view");
        // Every case gets its own credential and workspace, so no case can be served by another one's entries.
        return Stream.<BiFunction<String, String, Arguments>>of(
                (credential, workspace) -> arguments("another credential",
                        API_KEY, credential, workspace, none,
                        API_KEY, getRandomId(), workspace, none),
                (credential, workspace) -> arguments("another workspace",
                        API_KEY, credential, workspace, none,
                        API_KEY, credential, getRandomId(), none),
                (credential, workspace) -> arguments("another credential type",
                        API_KEY, credential, workspace, none,
                        CIPX_DEVICE_TOKEN, credential, workspace, none),
                (credential, workspace) -> arguments("the digest presented as the credential",
                        API_KEY, credential, workspace, none,
                        API_KEY, sha256Hex(credential), workspace, none),
                (credential, workspace) -> arguments("the key presented as the credential",
                        API_KEY, credential, workspace, none,
                        API_KEY, "authV4:ws:apikey:%s:%s".formatted(sha256Hex(credential), workspace), workspace,
                        none),
                (credential, workspace) -> arguments("separator moved from the credential to the workspace",
                        API_KEY, "%s:a".formatted(credential), workspace, none,
                        API_KEY, credential, "a:%s".formatted(workspace), none),
                (credential, workspace) -> arguments("separator moved from the workspace to the credential",
                        API_KEY, credential, "a:%s".formatted(workspace), none,
                        API_KEY, "%s:a".formatted(credential), workspace, none),
                (credential, workspace) -> arguments("workspace entry read as a permission entry",
                        API_KEY, credential, "dashboard_view:%s".formatted(workspace), none,
                        API_KEY, credential, workspace, dashboardView),
                (credential, workspace) -> arguments("permission entry read as a workspace entry",
                        API_KEY, credential, workspace, dashboardView,
                        API_KEY, credential, "dashboard_view:%s".formatted(workspace), none),
                (credential, workspace) -> arguments("a permission that was not granted",
                        API_KEY, credential, workspace, dashboardView,
                        API_KEY, credential, workspace, List.of("dashboard_view", "trace_delete")))
                .map(testCase -> testCase.apply(getRandomId(), getRandomId()));
    }

    @Test
    void resolve__whenOnlyPreviousFormatEntriesExist__thenMiss() {
        String apiKey = getRandomId();
        String workspaceName = getRandomId();
        // The layout this cache used before; nothing reads it any more.
        redisClient.<String, String>getMap("authV2-%s-%s".formatted(apiKey, workspaceName))
                .putAll(Map.of("userName", getRandomId(), "workspaceId", getRandomId(), "quotas", "[]"))
                .block();
        redisClient.getBucket("authV3-%s-%s-dashboard_view".formatted(apiKey, workspaceName))
                .set(getRandomId())
                .block();

        assertThat(cacheService.resolve(API_KEY, apiKey, workspaceName, List.of())).isEmpty();
        assertThat(cacheService.resolve(API_KEY, apiKey, workspaceName, List.of("dashboard_view"))).isEmpty();
    }

    @Test
    void resolve__whenEntryIsUnreadable__thenMiss() {
        String apiKey = getRandomId();
        String workspaceName = getRandomId();
        redisClient.getBucket("authV4:ws:apikey:%s:%s".formatted(sha256Hex(apiKey), workspaceName),
                StringCodec.INSTANCE)
                .set(getRandomId())
                .block();

        assertThat(cacheService.resolve(API_KEY, apiKey, workspaceName, List.of())).isEmpty();
    }

    @Test
    void resolve__whenAPermissionIsRequiredTwice__thenHit() {
        String apiKey = getRandomId();
        String workspaceName = getRandomId();
        cacheService.cache(API_KEY, apiKey, workspaceName, List.of("dashboard_view"),
                CacheService.AuthCredentials.builder()
                        .userName(getRandomId()).workspaceId(getRandomId()).build());

        assertThat(cacheService.resolve(API_KEY, apiKey, workspaceName, List.of("dashboard_view", "dashboard_view")))
                .isPresent();
    }

    @Test
    void cacheAndResolve__whenEveryFieldIsSet__thenTheWholeEntryIsReturned() {
        String apiKey = getRandomId();
        String workspaceName = getRandomId();
        var credentials = CacheService.AuthCredentials.builder()
                .userName(getRandomId())
                .workspaceId(getRandomId())
                .quotas(List.of(Quota.builder().type(Quota.QuotaType.OPIK_SPAN_COUNT).limit(25_000).used(1).build()))
                .permissions(List.of("original_data_view", "dataset_view"))
                .deviceId(UUID.randomUUID().toString())
                .build();

        cacheService.cache(API_KEY, apiKey, workspaceName, List.of("dashboard_view"), credentials);

        // The auth service did not name the workspace, so the requested name stands in for it.
        assertThat(cacheService.resolve(API_KEY, apiKey, workspaceName, List.of("dashboard_view")))
                .contains(credentials.toBuilder().workspaceName(workspaceName).build());
    }

    @Test
    void resolve__whenEntryHasPropertiesThisVersionDoesNotKnow__thenTheyAreIgnored() {
        String apiKey = getRandomId();
        String workspaceName = getRandomId();
        String userName = getRandomId();
        String workspaceId = getRandomId();
        // What a newer instance could write during a rolling upgrade.
        redisClient.getBucket("authV4:ws:apikey:%s:%s".formatted(sha256Hex(apiKey), workspaceName),
                StringCodec.INSTANCE)
                .set("""
                        {"user_name":"%s","workspace_id":"%s","workspace_name":"%s","added_later":{"a":1},
                        "quotas":[{"limit":3,"used":1,"type":"OPIK_SPAN_COUNT","added_later":true}],"permissions":[]}
                        """.formatted(userName, workspaceId, workspaceName))
                .block();

        assertThat(cacheService.resolve(API_KEY, apiKey, workspaceName, List.of()))
                .contains(CacheService.AuthCredentials.builder()
                        .userName(userName)
                        .workspaceId(workspaceId)
                        .workspaceName(workspaceName)
                        .quotas(List.of(
                                Quota.builder().type(Quota.QuotaType.OPIK_SPAN_COUNT).limit(3).used(1).build()))
                        .permissions(List.of())
                        .build());
    }

    @Test
    void resolveAndCache__whenRedisFails__thenTheFailureCarriesNoCommandDetails() {
        String apiKey = getRandomId();
        String workspaceName = getRandomId();
        String userName = getRandomId();
        // Shaped like the client's own messages, which list the command's keys and values.
        var redisFailure = new RedisTimeoutException("command: (PSETEX), params: [authV4:ws:apikey:%s:%s, %s]"
                .formatted(sha256Hex(apiKey), workspaceName, userName));
        var failingRedis = mock(RedissonReactiveClient.class);
        var buckets = mock(RBucketsReactive.class);
        var batch = mock(RBatchReactive.class, RETURNS_DEEP_STUBS);
        when(failingRedis.getBuckets(StringCodec.INSTANCE)).thenReturn(buckets);
        doReturn(Mono.error(redisFailure)).when(buckets).get(any(String[].class));
        when(failingRedis.createBatch()).thenReturn(batch);
        doReturn(Mono.error(redisFailure)).when(batch).execute();
        var failingCacheService = new AuthCredentialsCacheService(failingRedis, CACHE_TTL_IN_SECONDS);

        ThrowingConsumer<Throwable> carriesNoCommandDetails = failure -> {
            assertThat(Throwables.getStackTraceAsString(failure))
                    .contains(RedisTimeoutException.class.getName())
                    .doesNotContain(sha256Hex(apiKey), workspaceName, userName);
            assertThat(failure.getStackTrace()[0].getClassName())
                    .isEqualTo(AuthCredentialsCacheService.class.getName());
        };

        assertThatThrownBy(() -> failingCacheService.resolve(API_KEY, apiKey, workspaceName, List.of()))
                .satisfies(carriesNoCommandDetails);
        assertThatThrownBy(() -> failingCacheService.cache(API_KEY, apiKey, workspaceName, List.of(),
                CacheService.AuthCredentials.builder().userName(userName).workspaceId(getRandomId()).build()))
                .satisfies(carriesNoCommandDetails);
    }
}

package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.GuardrailType;
import com.comet.opik.api.GuardrailsValidation;
import com.comet.opik.api.GuardrailsValidationRequest;
import com.comet.opik.api.GuardrailsValidationRequest.ValidationDescriptor;
import com.comet.opik.api.ProjectStats;
import com.comet.opik.api.Trace;
import com.comet.opik.api.resources.utils.AuthTestUtils;
import com.comet.opik.api.resources.utils.ClickHouseContainerUtils;
import com.comet.opik.api.resources.utils.ClientSupportUtils;
import com.comet.opik.api.resources.utils.MigrationUtils;
import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import com.comet.opik.api.resources.utils.ProtectedEndpoint;
import com.comet.opik.api.resources.utils.RedisContainerUtils;
import com.comet.opik.api.resources.utils.TestDropwizardAppExtensionUtils;
import com.comet.opik.api.resources.utils.TestUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.api.resources.utils.resources.GuardrailsGenerator;
import com.comet.opik.api.resources.utils.resources.GuardrailsResourceClient;
import com.comet.opik.api.resources.utils.resources.TraceResourceClient;
import com.comet.opik.domain.GuardrailResult;
import com.comet.opik.domain.GuardrailsMapper;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.domain.stats.StatsMapper;
import com.comet.opik.extensions.DropwizardAppExtensionProvider;
import com.comet.opik.extensions.RegisterApp;
import com.comet.opik.infrastructure.auth.WorkspaceUserPermission;
import com.comet.opik.podam.PodamFactoryUtils;
import com.comet.opik.utils.JsonUtils;
import com.redis.testcontainers.RedisContainer;
import io.dropwizard.jersey.errors.ErrorMessage;
import org.apache.http.HttpStatus;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import ru.vyarus.dropwizard.guice.test.ClientSupport;
import ru.vyarus.dropwizard.guice.test.jupiter.ext.TestDropwizardAppExtension;
import uk.co.jemos.podam.api.PodamFactory;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.comet.opik.api.GuardrailsValidationRequest.MAX_TEXT_LENGTH;
import static com.comet.opik.api.resources.utils.ClickHouseContainerUtils.DATABASE_NAME;
import static com.comet.opik.domain.ProjectService.DEFAULT_PROJECT;
import static com.comet.opik.infrastructure.auth.WorkspaceUserPermission.TRACE_SPAN_THREAD_LOG;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static java.util.UUID.randomUUID;
import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;

@DisplayName("Guardrails Resource Test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DropwizardAppExtensionProvider.class)
public class GuardrailsResourceTest {
    private static final String API_KEY = randomUUID().toString();
    private static final String USER = randomUUID().toString();
    private static final String WORKSPACE_ID = randomUUID().toString();
    private static final String TEST_WORKSPACE = randomUUID().toString();
    private static final String TEXT_OVER_LIMIT = "text must be at most 16384 characters once JSON-encoded, where a "
            + "quote, backslash or line break counts as 2 and a non-ASCII character as 6";

    private final RedisContainer REDIS = RedisContainerUtils.newRedisContainer();
    private final MySQLContainer MYSQL_CONTAINER = MySQLContainerUtils.newMySQLContainer();
    private final GenericContainer<?> ZOOKEEPER_CONTAINER = ClickHouseContainerUtils.newZookeeperContainer();
    private final ClickHouseContainer CLICK_HOUSE_CONTAINER = ClickHouseContainerUtils
            .newClickHouseContainer(ZOOKEEPER_CONTAINER);

    private final WireMockUtils.WireMockRuntime wireMock;

    @RegisterApp
    private final TestDropwizardAppExtension APP;

    {
        Startables.deepStart(REDIS, MYSQL_CONTAINER, CLICK_HOUSE_CONTAINER, ZOOKEEPER_CONTAINER).join();

        wireMock = WireMockUtils.startWireMock();

        var databaseAnalyticsFactory = ClickHouseContainerUtils.newDatabaseAnalyticsFactory(
                CLICK_HOUSE_CONTAINER, DATABASE_NAME);

        MigrationUtils.runMysqlDbMigration(MYSQL_CONTAINER);
        MigrationUtils.runClickhouseDbMigration(CLICK_HOUSE_CONTAINER);

        APP = TestDropwizardAppExtensionUtils.newTestDropwizardAppExtension(
                MYSQL_CONTAINER.getJdbcUrl(), databaseAnalyticsFactory, wireMock.runtimeInfo(), REDIS.getRedisURI());
    }

    private final PodamFactory factory = PodamFactoryUtils.newPodamFactory();
    private static final IdGenerator idGenerator = TestIdGeneratorFactory.create();

    private TraceResourceClient traceResourceClient;
    private GuardrailsResourceClient guardrailsResourceClient;
    private GuardrailsGenerator guardrailsGenerator;

    @BeforeAll
    void setUpAll(ClientSupport client) {

        var baseURI = TestUtils.getBaseUrl(client);
        ClientSupportUtils.config(client);
        mockTargetWorkspace(API_KEY, TEST_WORKSPACE, WORKSPACE_ID);

        this.traceResourceClient = new TraceResourceClient(client, baseURI);
        this.guardrailsResourceClient = new GuardrailsResourceClient(client, baseURI);
        this.guardrailsGenerator = new GuardrailsGenerator();
    }

    private void mockTargetWorkspace(String apiKey, String workspaceName, String workspaceId) {
        AuthTestUtils.mockTargetWorkspace(wireMock.server(), apiKey, workspaceName, workspaceId, USER);
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
    }

    @Test
    @DisplayName("test create guardrails, get trace by id")
    void testCreateGuardrails_getTraceById() {
        String workspaceId = randomUUID().toString();
        mockTargetWorkspace(API_KEY, TEST_WORKSPACE, workspaceId);
        var trace = factory.manufacturePojo(Trace.class).toBuilder()
                .id(null)
                .projectName(DEFAULT_PROJECT)
                .usage(null)
                .feedbackScores(null)
                .build();
        var traceId = traceResourceClient.createTrace(trace, API_KEY, TEST_WORKSPACE);

        var guardrails = guardrailsGenerator.generateGuardrailsForTrace(traceId, idGenerator.generateId(),
                trace.projectName());

        guardrailsResourceClient.addBatch(guardrails, API_KEY, TEST_WORKSPACE);
        Trace actual = traceResourceClient.getById(traceId, TEST_WORKSPACE, API_KEY);

        assertThat(actual).isNotNull();
        assertThat(actual.guardrailsValidations())
                .withFailMessage("guardrails are expected to be grouped")
                .hasSize(1);
        assertGuardrailValidations(
                GuardrailsMapper.INSTANCE.mapToValidations(guardrails),
                actual.guardrailsValidations());
    }

    @Test
    @DisplayName("test create guardrails, find traces")
    void testCreateGuardrails_findTraces() {
        String workspaceId = randomUUID().toString();
        mockTargetWorkspace(API_KEY, TEST_WORKSPACE, workspaceId);
        var traces = PodamFactoryUtils.manufacturePojoList(factory, Trace.class).stream()
                .map(trace -> trace.toBuilder()
                        .projectName(DEFAULT_PROJECT)
                        .usage(null)
                        .feedbackScores(null)
                        .build())
                .toList();

        traceResourceClient.batchCreateTraces(traces, API_KEY, TEST_WORKSPACE);

        var guardrailsByTraceId = traces.stream()
                .collect(Collectors.toMap(Trace::id, trace -> Stream.concat(
                        // mimic two separate guardrails validation groups
                        guardrailsGenerator.generateGuardrailsForTrace(trace.id(), idGenerator.generateId(),
                                trace.projectName())
                                .stream(),
                        guardrailsGenerator.generateGuardrailsForTrace(trace.id(), idGenerator.generateId(),
                                trace.projectName())
                                .stream())
                        .toList()));

        guardrailsByTraceId.values()
                .forEach(guardrail -> guardrailsResourceClient.addBatch(guardrail, API_KEY,
                        TEST_WORKSPACE));
        Trace.TracePage actual = traceResourceClient.getTraces(DEFAULT_PROJECT, null, API_KEY, TEST_WORKSPACE,
                null, null, traces.size(), Map.of());

        assertThat(actual).isNotNull();
        assertThat(actual.content()).hasSize(traces.size());
        actual.content().forEach(actualTrace -> assertGuardrailValidations(
                GuardrailsMapper.INSTANCE.mapToValidations(guardrailsByTraceId.get(actualTrace.id())),
                actualTrace.guardrailsValidations()));
    }

    @Test
    @DisplayName("test create guardrails, failed count appears in trace stats")
    void getTraceStats_containsGuardrails() {
        String workspaceId = randomUUID().toString();
        mockTargetWorkspace(API_KEY, TEST_WORKSPACE, workspaceId);
        var traces = PodamFactoryUtils.manufacturePojoList(factory, Trace.class).stream()
                .map(trace -> trace.toBuilder()
                        .projectName(DEFAULT_PROJECT)
                        .usage(null)
                        .feedbackScores(null)
                        .build())
                .toList();

        traceResourceClient.batchCreateTraces(traces, API_KEY, TEST_WORKSPACE);

        var guardrailsByTraceId = traces.stream()
                .collect(Collectors.toMap(Trace::id, trace -> guardrailsGenerator.generateGuardrailsForTrace(
                        trace.id(), idGenerator.generateId(), trace.projectName())));

        guardrailsByTraceId.values()
                .forEach(guardrail -> guardrailsResourceClient.addBatch(guardrail, API_KEY,
                        TEST_WORKSPACE));
        var expectedFailedCount = guardrailsByTraceId.values().stream()
                .flatMap(List::stream)
                .filter(guardrail -> guardrail.result() == GuardrailResult.FAILED)
                .count();
        var expected = new ProjectStats.CountValueStat(StatsMapper.GUARDRAILS_FAILED_COUNT, expectedFailedCount);

        ProjectStats actualStats = traceResourceClient.getTraceStats(DEFAULT_PROJECT, null, API_KEY,
                TEST_WORKSPACE, null, Map.of());

        assertThat(actualStats).isNotNull();
        assertThat(actualStats.stats()).contains(expected);
    }

    static Stream<Arguments> validTexts() {
        return Stream.of(
                Arguments.of("a short text", "some text"),
                // With its quotes, the JSON encoding is exactly at the decision service's limit.
                Arguments.of("an ASCII text at the limit", "a".repeat(MAX_TEXT_LENGTH - 2)),
                // Each Cyrillic letter counts 6 and the two ASCII letters 1 each: 16,384 with the quotes.
                Arguments.of("a non-ASCII text at the limit", "я".repeat((MAX_TEXT_LENGTH - 2) / 6) + "aa"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("validTexts")
    @DisplayName("guardrail validations are forbidden while the backend does not run guardrails")
    void validate__whenGuardrailsAreOff__thenForbidden(String scenario, String text) {
        var request = GuardrailsValidationRequest.builder()
                .text(text)
                .validations(List.of(promptInjection()))
                .build();

        try (var response = guardrailsResourceClient.validate(request, API_KEY, TEST_WORKSPACE)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
            assertThat(response.readEntity(ErrorMessage.class).getMessage())
                    .isEqualTo("Guardrails validation service is not enabled");
        }
    }

    @Test
    @DisplayName("while the backend does not run guardrails, a validation never asks the platform about the organization")
    void validate__whenGuardrailsAreOff__thenThePlatformIsNotAsked() {
        var request = GuardrailsValidationRequest.builder()
                .text("some text")
                .validations(List.of(promptInjection()))
                .build();

        try (var response = guardrailsResourceClient.validate(request, API_KEY, TEST_WORKSPACE)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_FORBIDDEN);
        }
        wireMock.server().verify(0, postRequestedFor(urlPathMatching("/opik/workspace-features.*")));
    }

    static Stream<Arguments> invalidValidationRequests() {
        return Stream.of(
                Arguments.of("blank text", GuardrailsValidationRequest.builder()
                        .text("  ")
                        .validations(List.of(promptInjection()))
                        .build(), "text must not be blank"),
                Arguments.of("an ASCII text over the limit", GuardrailsValidationRequest.builder()
                        .text("a".repeat(MAX_TEXT_LENGTH - 1))
                        .validations(List.of(promptInjection()))
                        .build(), TEXT_OVER_LIMIT),
                // Each line break is escaped to two characters, so a text shorter than the limit can exceed it.
                Arguments.of("a text over the limit once encoded", GuardrailsValidationRequest.builder()
                        .text("a\n".repeat(MAX_TEXT_LENGTH / 3))
                        .validations(List.of(promptInjection()))
                        .build(), TEXT_OVER_LIMIT),
                Arguments.of("a non-ASCII text over the limit", GuardrailsValidationRequest.builder()
                        .text("я".repeat((MAX_TEXT_LENGTH - 2) / 6 + 1))
                        .validations(List.of(promptInjection()))
                        .build(), TEXT_OVER_LIMIT),
                Arguments.of("no checks", GuardrailsValidationRequest.builder()
                        .text("some text")
                        .validations(List.of())
                        .build(), "validations size must be between 1 and 32"),
                Arguments.of("more than 32 checks", GuardrailsValidationRequest.builder()
                        .text("some text")
                        .validations(Collections.nCopies(33, promptInjection()))
                        .build(), "validations size must be between 1 and 32"),
                Arguments.of("a null check", GuardrailsValidationRequest.builder()
                        .text("some text")
                        .validations(Arrays.asList(promptInjection(), null))
                        .build(), "validations[1].<list element> must not be null"),
                // A JSON tree, so the explicit null reaches the server rather than being dropped by the client.
                Arguments.of("an explicit null config", JsonUtils.getJsonNodeFromString(
                        "{\"text\":\"some text\",\"validations\":[{\"type\":\"PROMPT_INJECTION\",\"config\":null}]}"),
                        "validations[0].config must not be null"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidValidationRequests")
    @DisplayName("invalid guardrail validation requests are rejected")
    void validate__whenRequestIsInvalid__thenUnprocessable(String scenario, Object request,
            String expectedError) {
        try (var response = guardrailsResourceClient.validate(request, API_KEY, TEST_WORKSPACE)) {
            assertThat(response.getStatus()).isEqualTo(HttpStatus.SC_UNPROCESSABLE_ENTITY);
            assertThat(response.readEntity(com.comet.opik.api.error.ErrorMessage.class).errors())
                    .containsExactly(expectedError);
        }
    }

    private static ValidationDescriptor promptInjection() {
        return ValidationDescriptor.builder()
                .type(GuardrailType.PROMPT_INJECTION)
                .config(JsonUtils.getJsonNodeFromString("{}"))
                .build();
    }

    private void assertGuardrailValidations(List<GuardrailsValidation> expected, List<GuardrailsValidation> actual) {
        assertThat(actual).hasSize(expected.size());
        expected.forEach(expectedValidation -> {
            var actualValidation = actual.stream()
                    .filter(validation -> validation.spanId().equals(expectedValidation.spanId()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("expected validation not found: " +
                            expectedValidation.spanId()));
            assertThat(actualValidation.checks()).containsExactlyInAnyOrder(expectedValidation.checks()
                    .toArray(new GuardrailsValidation.Check[0]));
        });
    }

    @Nested
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    @DisplayName("Required permissions")
    class RequiredPermissionsTest {

        private String baseURI;
        private ClientSupport client;

        @BeforeAll
        void setUpAll(ClientSupport client) {
            this.baseURI = TestUtils.getBaseUrl(client);
            this.client = client;
        }

        static Stream<ProtectedEndpoint> protectedEndpoints() {
            return Stream.of(
                    ProtectedEndpoint.post("/v1/private/guardrails", TRACE_SPAN_THREAD_LOG),
                    ProtectedEndpoint.post("/v1/private/guardrails/validations", TRACE_SPAN_THREAD_LOG));
        }

        static Stream<Arguments> permissionDenials() {
            return ProtectedEndpoint.permissionDenials(protectedEndpoints());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("protectedEndpoints")
        @DisplayName("Endpoint passes exactly its required permissions to the auth endpoint")
        void endpointPassesExactlyItsRequiredPermissions(ProtectedEndpoint endpoint) {
            endpoint.assertSendsRequiredPermissions(wireMock.server(), client, baseURI);
        }

        @ParameterizedTest(name = "{0} without {1}")
        @MethodSource("permissionDenials")
        @DisplayName("Endpoint returns 403 when a required permission is denied")
        void endpointReturnsForbiddenWhenRequiredPermissionDenied(ProtectedEndpoint endpoint,
                WorkspaceUserPermission deniedPermission) {
            endpoint.assertForbiddenWhenDenied(wireMock.server(), client, baseURI, deniedPermission);
        }
    }
}

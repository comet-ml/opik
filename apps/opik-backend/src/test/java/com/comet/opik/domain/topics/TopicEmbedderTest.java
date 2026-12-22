package com.comet.opik.domain.topics;

import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.resources.utils.TestHttpClientUtils;
import com.comet.opik.domain.WorkspaceNameService;
import com.comet.opik.domain.topics.TopicVectorsDAO.Candidate;
import com.comet.opik.infrastructure.inference.InferenceClient;
import com.comet.opik.infrastructure.inference.InferenceContract;
import com.github.tomakehurst.wiremock.WireMockServer;
import io.dropwizard.util.Duration;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.mock;

/**
 * The embedder on the real inference client, against {@code /v1/embed} stubbed in WireMock by {@link TopicEmbedStub}.
 * The tick's clock is a test clock that starts at the wall clock when the embed starts, because the client checks
 * each call's deadline against the wall clock; a call takes the tick's time only when a test moves the test clock.
 */
@DisplayName("topic embedder")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TopicEmbedderTest {

    private static final String BAD = "bad";

    private final TopicEmbedStub stub = new TopicEmbedStub();
    private final WireMockServer wireMock = new WireMockServer(wireMockConfig().dynamicPort().extensions(stub));
    private final String workspaceId = TopicsTestData.newId().toString();
    private final TopicVectorsMetrics.Workspace workspace = TopicVectorsMetrics.Workspace.unnamed(workspaceId);
    private Instant now;
    private TopicsTestClock clock;

    {
        wireMock.start();
        wireMock.stubFor(TopicEmbedStub.mapping());
    }

    @AfterAll
    void afterAll() {
        wireMock.stop();
    }

    @BeforeEach
    void setUp() {
        stub.reset();
        wireMock.resetRequests();
        now = Instant.now();
        clock = new TopicsTestClock(now);
    }

    @Test
    @DisplayName("a refused chunk is sent again in halves only while MAX_SPLIT_CALLS lasts: the inputs refused alone get "
            + "a status row, the rest are refused for this tick only")
    void embedWhenChunkRefusedSplitsWithinMaxSplitCalls() {
        stub.refuseAll(workspaceId);

        var outcome = embed(candidates(256, -1), 256, 50, 10);

        assertThat(stub.calls()).isEqualTo(1 + TopicEmbedder.MAX_SPLIT_CALLS);
        assertThat(outcome.vectors()).isEmpty();
        assertThat(outcome.skipped()).isEqualTo(Map.of(SkipReason.EMBED_REFUSED, 256));
        // The bound is the contract: which two inputs the halving reaches alone depends on the split order.
        assertThat(outcome.statuses()).hasSize(2)
                .allMatch(status -> status.reason() == SkipReason.EMBED_REFUSED);
        assertThat(stub.requests()).allSatisfy(request -> assertThat(
                InferenceContract.validateEndpoint(InferenceContract.EMBED, "request", request)).isEmpty());
    }

    @Test
    @DisplayName("one bad input in a refused chunk costs only itself: the others get their vectors")
    void embedWhenOneInputBadRefusesOnlyIt() {
        stub.refuse(BAD);
        var candidates = candidates(8, 5);

        var outcome = embed(candidates, 8, 50, 10);

        var good = candidates.stream().filter(candidate -> !candidate.summary().equals(BAD)).toList();
        // Recursive: a vector is a float[], which the record's equals compares by identity.
        assertThat(outcome).usingRecursiveComparison().isEqualTo(new ChunkOutcome(
                good.stream().map(TopicEmbedderTest::vector).toList(),
                Map.of(SkipReason.EMBED_REFUSED, 1),
                List.of(new TopicVectorStatus(candidates.get(5), SkipReason.EMBED_REFUSED))));
        // 8, then 4 + 4, then 2 + 2 of the bad half, then 1 + 1 of the bad pair.
        assertThat(stub.calls()).isEqualTo(7);
    }

    static Stream<Arguments> backOffs() {
        return Stream.of(
                arguments(429, "{\"error\":{\"code\":\"rate_limited\",\"message\":\"m\"}}"),
                // Refusals of the workspace itself, not of the inputs: every later chunk would get the same answer.
                arguments(401, "{\"error\":{\"code\":\"unauthorized\",\"message\":\"m\"}}"),
                arguments(403, "{\"error\":{\"code\":\"org_not_allowed\",\"message\":\"m\"}}"),
                // An unknown code and no retryable flag.
                arguments(503, "{\"error\":{\"code\":\"something_new\",\"message\":\"m\"}}"));
    }

    @ParameterizedTest(name = "status {0}")
    @MethodSource("backOffs")
    @DisplayName("a 429, a 401, a 403, or a 5xx with an unknown code and no retryable flag ends the workspace's calls "
            + "after one: that chunk and every later one are embed_failed")
    void embedWhenWorkspaceRefusedOrBusyBacksOffAfterOneCall(int status, String body) {
        stub.fail(workspaceId, status, body);

        var outcome = embed(candidates(4, -1), 2, 50, 10);

        assertThat(stub.calls()).isOne();
        assertThat(outcome).isEqualTo(ChunkOutcome.skipped(SkipReason.EMBED_FAILED, 4));
    }

    @Test
    @DisplayName("each call of the halving needs embedTimeout left: the halves the budget doesn't reach are over_budget")
    void embedWhenBudgetEndsSkipsTheRestAsOverBudget() {
        stub.refuseAll(workspaceId);
        stub.beforeAnswer(() -> clock.advance(java.time.Duration.ofSeconds(3)));

        // 5s, 1s embed timeout, every call 3s: the chunk's call and its first half's; nothing after.
        var outcome = embed(candidates(4, -1), 4, 5, 1);

        assertThat(stub.calls()).isEqualTo(2);
        assertThat(outcome).isEqualTo(ChunkOutcome.skipped(SkipReason.OVER_BUDGET, 4));
    }

    private ChunkOutcome embed(List<Candidate> candidates, int batchSize, int budgetSeconds, int timeoutSeconds) {
        var opikConfig = TestConfigUtils.loadConfigTest();
        opikConfig.getInference().setUrl(wireMock.baseUrl());
        opikConfig.getInference().setCredential(RandomStringUtils.secure().nextAlphanumeric(20));
        var topics = opikConfig.getTopics();
        topics.getVectors().setEmbedBatchSize(batchSize);
        topics.getVectors().setEmbedTimeout(Duration.seconds(timeoutSeconds));
        var client = new InferenceClient(TestHttpClientUtils.client(), opikConfig.getInference(),
                opikConfig.getAiLabels(), Clock.systemUTC());
        // The name lookup is not used by an embed call's metrics.
        var metrics = new TopicVectorsMetrics(mock(WorkspaceNameService.class),
                TopicsMetricsReader.meter(InMemoryMetricReader.create()));
        // The tick starts now: the client checks each call's deadline against the wall clock.
        var start = Instant.now();
        clock.set(start);
        return new TopicEmbedder(topics, client, metrics)
                .embed(workspace, candidates, TickBudget.of(start, java.time.Duration.ofSeconds(budgetSeconds), clock))
                .reduce(ChunkOutcome.EMPTY, ChunkOutcome::plus)
                .block();
    }

    /** {@code count} candidates with random summaries; the one at {@code bad} (none when negative) has {@link #BAD}. */
    private List<Candidate> candidates(int count, int bad) {
        return IntStream.range(0, count)
                .mapToObj(i -> Candidate.builder().workspaceId(workspaceId).projectId(TopicsTestData.newId())
                        .traceId(TopicsTestData.newId()).traceCreatedAt(now).taskVersion(1).statusUpdatedAt(now)
                        .summary(i == bad ? BAD : RandomStringUtils.secure().nextAlphanumeric(30)).build())
                .toList();
    }

    /** The vector the embedder writes for the candidate: the stub's vector of its summary, scaled to length 1. */
    private static TopicVector vector(Candidate candidate) {
        return TopicVector.builder()
                .workspaceId(candidate.workspaceId())
                .projectId(candidate.projectId())
                .task(TopicEmbedding.SUMMARY_TASK)
                .traceId(candidate.traceId())
                .traceCreatedAt(candidate.traceCreatedAt())
                .taskVersion(candidate.taskVersion())
                .embedModel(TopicEmbedding.MODEL)
                .embedDimensions(TopicEmbedding.DIMENSIONS)
                .text(candidate.summary())
                .vector(TopicVectorsFixtures.expectedVector(candidate.summary()))
                .build();
    }
}

package com.comet.opik.domain.evaluators;

import com.comet.opik.api.FeedbackScoreItem.FeedbackScoreBatchItem;
import com.comet.opik.api.ScoreSource;
import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.infrastructure.JudgeAlignmentConfig;
import com.comet.opik.infrastructure.OpikConfiguration;
import io.dropwizard.util.Duration;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Transient ClickHouse errors can't be caused on demand in JudgeScoreVersionsTest, so the DAO is mocked here. */
@Isolated("It replaces the global OpenTelemetry")
class JudgeScoreVersionServiceTest {

    private static final int RETRIES = 3;
    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();

    private final InMemoryMetricReader metricReader = InMemoryMetricReader.create();
    private final JudgeScoreVersionDAO dao = mock(JudgeScoreVersionDAO.class);
    private final AtomicInteger attempts = new AtomicInteger();
    private final JudgeAnswer answer = JudgeAnswer.builder()
            .workspaceId(ID_GENERATOR.generateId().toString()).workspaceName("name").userName("user")
            .projectId(ID_GENERATOR.generateId())
            .ruleId(ID_GENERATOR.generateId()).ruleVersion(2).traceId(ID_GENERATOR.generateId())
            .scores(List.of(score("Relevance"), score("Tone")))
            .build();

    private JudgeScoreVersionService service;

    @BeforeEach
    void setUp() {
        GlobalOpenTelemetry.resetForTest();
        GlobalOpenTelemetry.set(OpenTelemetrySdk.builder()
                .setMeterProvider(SdkMeterProvider.builder().registerMetricReader(metricReader).build()).build());
        var config = new JudgeAlignmentConfig();
        config.setEnabledWorkspaces(Set.of(answer.workspaceId()));
        config.setInsertRetries(RETRIES);
        config.setInsertBackoff(Duration.milliseconds(10));
        var configuration = mock(OpikConfiguration.class);
        when(configuration.getJudgeAlignment()).thenReturn(config);
        service = new JudgeScoreVersionService(dao, configuration);
    }

    @AfterEach
    void tearDown() {
        GlobalOpenTelemetry.resetForTest();
    }

    @Test
    void aTransientErrorIsRetriedAndTheRowsCountAsSaved() {
        failTheFirst(RETRIES, new SocketTimeoutException());

        save();

        assertThat(attempts).hasValue(RETRIES + 1);
        assertThat(rows()).isEqualTo(Map.of("success", 2L));
    }

    @Test
    void theRowsCountAsFailedWhenTheRetriesRunOut() {
        failTheFirst(RETRIES + 1, new SocketTimeoutException());

        save();

        assertThat(attempts).hasValue(RETRIES + 1);
        assertThat(rows()).isEqualTo(Map.of("error SocketTimeoutException", 2L));
    }

    @Test
    void aPermanentErrorIsNotRetried() {
        failTheFirst(1, new IllegalStateException());

        save();

        assertThat(attempts).hasValue(1);
        assertThat(rows()).isEqualTo(Map.of("error IllegalStateException", 2L));
    }

    private void failTheFirst(int failures, Exception error) {
        when(dao.insert(any())).thenReturn(Mono.defer(
                () -> attempts.incrementAndGet() <= failures ? Mono.error(error) : Mono.just(2L)));
    }

    private void save() {
        service.save(answer).block();
    }

    private Map<String, Long> rows() {
        return metricReader.collectAllMetrics().stream()
                .filter(metric -> metric.getName().equals("online_scoring_judge_score_versions_total"))
                .flatMap(metric -> metric.getLongSumData().getPoints().stream())
                .collect(Collectors.toMap(JudgeScoreVersionServiceTest::label, LongPointData::getValue));
    }

    private static String label(LongPointData point) {
        var labels = point.getAttributes().asMap().entrySet().stream()
                .collect(Collectors.toMap(entry -> entry.getKey().getKey(), entry -> entry.getValue().toString()));
        assertThat(labels).containsEntry("workspace_name", "name").containsKey("workspace_id");
        return labels.containsKey("error_type")
                ? labels.get("result") + " " + labels.get("error_type")
                : labels.get("result");
    }

    private static FeedbackScoreBatchItem score(String name) {
        return FeedbackScoreBatchItem.builder().id(ID_GENERATOR.generateId()).name(name).value(BigDecimal.ONE)
                .source(ScoreSource.ONLINE_SCORING).build();
    }
}

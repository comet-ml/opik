package com.comet.opik.domain;

import com.comet.opik.api.Dataset;
import com.comet.opik.api.DatasetItem;
import com.comet.opik.api.DatasetType;
import com.comet.opik.api.Visibility;
import com.comet.opik.api.sorting.SortingFactoryDatasets;
import com.comet.opik.infrastructure.FeatureFlags;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.lock.LockService;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.util.context.Context;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("DatasetItemService:")
class DatasetItemServiceFilterDataTest {

    private final DatasetItemVersionDAO versionDao = mock(DatasetItemVersionDAO.class);
    private final DatasetService datasetService = mock(DatasetService.class);
    private final FeatureFlags featureFlags = mock(FeatureFlags.class);

    private final DatasetItemServiceImpl service = new DatasetItemServiceImpl(
            mock(DatasetItemDAO.class),
            versionDao,
            datasetService,
            mock(DatasetVersionService.class),
            mock(ExperimentDAO.class),
            mock(TraceService.class),
            mock(SpanService.class),
            mock(TraceEnrichmentService.class),
            mock(SpanEnrichmentService.class),
            mock(IdGenerator.class),
            mock(SortingFactoryDatasets.class),
            mock(TransactionTemplate.class),
            featureFlags,
            mock(DatasetVersioningMigrationService.class),
            mock(ProjectService.class),
            mock(OpikConfiguration.class),
            mock(LockService.class));

    @Test
    void authorizesAnItemAwayFromTheNonBlockingResponseThread() {
        var idGenerator = TestIdGeneratorFactory.create();
        var datasetId = idGenerator.generateId();
        var itemId = idGenerator.generateId();
        var versionId = idGenerator.generateId();
        var workspaceId = UUID.randomUUID().toString();
        var visibility = Visibility.PUBLIC;
        var item = DatasetItem.builder().id(itemId).datasetId(datasetId).build();
        when(featureFlags.isDatasetVersioningEnabled()).thenReturn(true);
        when(versionDao.getItemById(itemId, versionId)).thenReturn(Mono.just(item).publishOn(Schedulers.parallel()));
        when(datasetService.findById(datasetId, workspaceId, visibility)).thenAnswer(invocation -> {
            assertThat(Schedulers.isInNonBlockingThread()).as("the dataset lookup can block").isFalse();
            return Dataset.builder().id(datasetId).build();
        });

        assertThat(service.get(itemId, versionId)
                .contextWrite(
                        Context.of(RequestContext.WORKSPACE_ID, workspaceId, RequestContext.VISIBILITY, visibility))
                .block()).isEqualTo(item);
        verify(datasetService).findById(datasetId, workspaceId, visibility);
    }

    private static final Map<String, JsonNode> ENRICHED_DATA = Map.of(
            "input", JsonUtils.getJsonNodeFromString("{\"topic\":\"Formula1\",\"lang\":\"en\"}"),
            "expected_output", JsonUtils.getJsonNodeFromString("{\"answer\":\"F1 is a sport\"}"),
            "metadata", JsonUtils.getJsonNodeFromString("{\"model\":\"gpt-4\"}"));

    static Stream<Arguments> filterDataForDatasetType() {
        return Stream.of(
                Arguments.of(
                        "TEST_SUITE unwraps input fields as top-level data",
                        DatasetType.TEST_SUITE,
                        ENRICHED_DATA,
                        Map.of(
                                "topic", JsonUtils.getJsonNodeFromString("\"Formula1\""),
                                "lang", JsonUtils.getJsonNodeFromString("\"en\""))),
                Arguments.of(
                        "DATASET preserves original data",
                        DatasetType.DATASET,
                        ENRICHED_DATA,
                        ENRICHED_DATA),
                Arguments.of(
                        "TEST_SUITE with missing input returns empty map",
                        DatasetType.TEST_SUITE,
                        Map.of("expected_output",
                                JsonUtils.getJsonNodeFromString("{\"answer\":\"F1 is a sport\"}")),
                        Map.<String, JsonNode>of()),
                Arguments.of(
                        "TEST_SUITE with string input wraps under input key",
                        DatasetType.TEST_SUITE,
                        Map.of("input", JsonUtils.getJsonNodeFromString("\"just a string\"")),
                        Map.of("input", JsonUtils.getJsonNodeFromString("\"just a string\""))),
                Arguments.of(
                        "TEST_SUITE with array input wraps under input key",
                        DatasetType.TEST_SUITE,
                        Map.of("input", JsonUtils.getJsonNodeFromString("[{\"role\":\"user\",\"content\":\"hello\"}]")),
                        Map.of("input",
                                JsonUtils.getJsonNodeFromString("[{\"role\":\"user\",\"content\":\"hello\"}]"))),
                Arguments.of(
                        "TEST_SUITE with numeric input wraps under input key",
                        DatasetType.TEST_SUITE,
                        Map.of("input", JsonUtils.getJsonNodeFromString("42")),
                        Map.of("input", JsonUtils.getJsonNodeFromString("42"))),
                Arguments.of(
                        "TEST_SUITE with boolean input wraps under input key",
                        DatasetType.TEST_SUITE,
                        Map.of("input", JsonUtils.getJsonNodeFromString("true")),
                        Map.of("input", JsonUtils.getJsonNodeFromString("true"))),
                Arguments.of(
                        "TEST_SUITE with null input returns empty map",
                        DatasetType.TEST_SUITE,
                        Map.of("input", JsonUtils.getJsonNodeFromString("null")),
                        Map.<String, JsonNode>of()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void filterDataForDatasetType(String description, DatasetType datasetType,
            Map<String, JsonNode> input, Map<String, JsonNode> expected) {
        var result = service.filterDataForDatasetType(input, datasetType);
        assertThat(result).isEqualTo(expected);
    }
}

package com.comet.opik.api.resources.utils;

import com.comet.opik.api.Span;
import com.comet.opik.infrastructure.db.TransactionTemplateAsync;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.RandomStringUtils;
import reactor.core.publisher.Mono;
import uk.co.jemos.podam.api.PodamFactory;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@UtilityClass
public class SpanCostTestUtils {

    public static final Map<String, Integer> ONE_MILLION_IN_100K_OUT = Map.of(
            "prompt_tokens", 1_000_000, "completion_tokens", 100_000);
    public static final Map<String, Integer> ONE_MILLION_EACH = Map.of(
            "prompt_tokens", 1_000_000, "completion_tokens", 1_000_000);

    private record StoredCost(BigDecimal cost, String version) {
    }

    public static String randomModelName() {
        return RandomStringUtils.secure().nextAlphanumeric(12).toLowerCase(Locale.ROOT);
    }

    public static ObjectNode fixedPrice(String model, String provider, String inputPrice, String outputPrice) {
        return JsonUtils.createObjectNode()
                .put("model", model)
                .put("provider", provider)
                .put("kind", "fixed")
                .put("input_price", inputPrice)
                .put("output_price", outputPrice);
    }

    public static Span spanToPrice(PodamFactory podamFactory, String model, String provider,
            Map<String, Integer> usage) {
        return podamFactory.manufacturePojo(Span.class).toBuilder()
                .projectName("project-" + RandomStringUtils.secure().nextAlphanumeric(16))
                .projectId(null)
                .model(model)
                .provider(provider)
                .usage(usage)
                .metadata(null)
                .totalEstimatedCost(null)
                .feedbackScores(null)
                .build();
    }

    // total_estimated_cost_version is in no span JSON view, so the API can't return it: read the stored row.
    public static void assertStoredCost(TransactionTemplateAsync templateAsync, UUID spanId, String expectedCost,
            String expectedVersion) {
        var stored = templateAsync.nonTransaction(connection -> {
            var statement = connection.createStatement("""
                    SELECT total_estimated_cost, total_estimated_cost_version
                    FROM spans
                    WHERE id = :id
                    ORDER BY last_updated_at DESC
                    LIMIT 1
                    """);
            statement.bind("id", spanId);
            return Mono.from(statement.execute())
                    .flatMap(result -> Mono.from(result.map((row, meta) -> new StoredCost(
                            row.get("total_estimated_cost", BigDecimal.class),
                            row.get("total_estimated_cost_version", String.class)))));
        }).block();

        assertThat(stored)
                .usingRecursiveComparison()
                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .isEqualTo(new StoredCost(new BigDecimal(expectedCost), expectedVersion));
    }
}

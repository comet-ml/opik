package com.comet.opik.api.resources.utils;

import com.comet.opik.api.Span;
import com.comet.opik.api.resources.utils.resources.SpanResourceClient;
import com.comet.opik.utils.JsonUtils;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.RandomStringUtils;
import uk.co.jemos.podam.api.PodamFactory;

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

    public static void assertCost(SpanResourceClient spanResourceClient, UUID spanId, String workspaceName,
            String apiKey, String expectedCost) {
        assertThat(spanResourceClient.getById(spanId, workspaceName, apiKey).totalEstimatedCost())
                .isEqualByComparingTo(expectedCost);
    }
}

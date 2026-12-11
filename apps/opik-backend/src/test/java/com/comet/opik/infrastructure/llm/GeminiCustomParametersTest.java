package com.comet.opik.infrastructure.llm;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Gemini custom parameters: read under the names of Google's GenerateContentConfig")
class GeminiCustomParametersTest {

    @Test
    @DisplayName("Opik's thinking level stays out of what goes to Google")
    void thinkingLevelStaysOut() {
        var customParameters = Map.<String, Object>of("thinking", Map.of("level", "high"), "topK", 40);

        assertThat(GeminiCustomParameters.parse(customParameters))
                .isEqualTo(GeminiCustomParameters.builder().topK(40).build());
        assertThat(GeminiCustomParameters.parse(Map.of("thinking", Map.of("level", "high"))))
                .isEqualTo(GeminiCustomParameters.NONE);
        assertThat(GeminiCustomParameters.thinkingOnly(customParameters))
                .contains(Map.of("thinking", Map.of("level", "high")));
    }

    @Test
    @DisplayName("a null thinking level is no thinking level")
    void nullThinkingLevel() {
        var customParameters = new HashMap<String, Object>();
        customParameters.put("thinking", null);

        assertThat(GeminiCustomParameters.thinkingOnly(customParameters)).isEmpty();
    }

    @Test
    @DisplayName("a null value leaves the setting to the panel")
    void nullValueIsUnset() {
        var customParameters = new HashMap<String, Object>();
        customParameters.put("topK", null);

        assertThat(GeminiCustomParameters.parse(customParameters)).isEqualTo(GeminiCustomParameters.NONE);
        assertThat(GeminiCustomParameters.merger(customParameters)).isEmpty();
    }
}

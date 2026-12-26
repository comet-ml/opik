package com.comet.opik.infrastructure.llm.openrouter;

import com.comet.opik.infrastructure.llm.customllm.ProviderRequestRefusedException.Reason;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class OpenRouterRegionTest {

    private static final String GLOBAL_URL = "https://openrouter.ai/api/v1";
    private static final String EU_URL = "https://eu.openrouter.ai/api/v1";
    private static final String US_URL = "https://us.openrouter.ai/api/v1";
    private static final String PROXY_URL = "https://llm-proxy.example.com/openrouter/api/v1";

    @Nested
    class FromUrl {

        static Stream<Arguments> knownHosts() {
            return Stream.of(
                    arguments(GLOBAL_URL, OpenRouterRegion.GLOBAL),
                    arguments("https://openrouter.ai/api/alpha/decisions", OpenRouterRegion.GLOBAL),
                    arguments(EU_URL, OpenRouterRegion.EU),
                    arguments("https://eu.openrouter.ai/api/alpha/decisions", OpenRouterRegion.EU),
                    arguments(US_URL, OpenRouterRegion.US),
                    arguments("https://EU.OpenRouter.AI/api/v1", OpenRouterRegion.EU),
                    arguments("https://eu.openrouter.ai:443/api/v1", OpenRouterRegion.EU),
                    arguments("http://us.openrouter.ai", OpenRouterRegion.US),
                    arguments("https://user@eu.openrouter.ai/api/v1", OpenRouterRegion.EU),
                    arguments("https://openrouter.ai.", OpenRouterRegion.GLOBAL),
                    arguments("https://eu.openrouter.ai./api/v1", OpenRouterRegion.EU),
                    arguments("https://us.openrouter.ai./api/alpha/decisions", OpenRouterRegion.US));
        }

        @ParameterizedTest(name = "{0} -> {1}")
        @MethodSource("knownHosts")
        void mapsExactOpenRouterHostToItsRegion(String url, OpenRouterRegion expected) {
            assertThat(OpenRouterRegion.fromUrl(url)).isEqualTo(expected);
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {
                PROXY_URL,
                "https://api.openrouter.ai/api/v1",
                "https://eu.openrouter.ai.example.com/api/v1",
                "https://example.com/eu.openrouter.ai/api/v1",
                "https://eu.openrouter.ai@example.com/api/v1",
                "https://eu.openrouter.ai.example.com./api/v1",
                "eu.openrouter.ai/api/v1",
                "https://eu.openrouter.ai/{model}",
                "not a url"})
        void mapsAnyOtherUrlToUnknown(String url) {
            assertThat(OpenRouterRegion.fromUrl(url)).isEqualTo(OpenRouterRegion.UNKNOWN);
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = "  ")
        void mapsMissingUrlToUnknown(String url) {
            assertThat(OpenRouterRegion.fromUrl(url)).isEqualTo(OpenRouterRegion.UNKNOWN);
        }
    }

    @Nested
    class Effective {

        static Stream<Arguments> workspaceBaseUrlWins() {
            return Stream.of(
                    arguments(EU_URL, GLOBAL_URL, OpenRouterRegion.EU),
                    arguments(US_URL, EU_URL, OpenRouterRegion.US),
                    arguments(GLOBAL_URL, EU_URL, OpenRouterRegion.GLOBAL),
                    arguments(PROXY_URL, EU_URL, OpenRouterRegion.UNKNOWN));
        }

        @ParameterizedTest(name = "workspace {0}, server {1} -> {2}")
        @MethodSource("workspaceBaseUrlWins")
        void usesWorkspaceBaseUrlWhenSet(String workspaceBaseUrl, String serverUrl, OpenRouterRegion expected) {
            assertThat(OpenRouterRegion.effective(workspaceBaseUrl, serverUrl)).isEqualTo(expected);
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = "  ")
        void fallsBackToServerUrlWithoutWorkspaceBaseUrl(String workspaceBaseUrl) {
            assertThat(OpenRouterRegion.effective(workspaceBaseUrl, EU_URL)).isEqualTo(OpenRouterRegion.EU);
        }

        @Test
        void isUnknownWithNeitherUrl() {
            assertThat(OpenRouterRegion.effective(null, null)).isEqualTo(OpenRouterRegion.UNKNOWN);
        }
    }

    @Nested
    class DecisionModelAvailability {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {"~typesafe/jev-latest", "typesafe/jev-1.13", "google/gemini-decision-1"})
        void decisionModelIsServedOnlyOnTheGlobalHost(String model) {
            assertThat(OpenRouterDecisionModel.isServedIn(model, OpenRouterRegion.GLOBAL)).isTrue();
            assertThat(OpenRouterDecisionModel.isServedIn(model, OpenRouterRegion.EU)).isFalse();
            assertThat(OpenRouterDecisionModel.isServedIn(model, OpenRouterRegion.US)).isFalse();
        }

        @Test
        void aModelThatIsNotADecisionModelIsServedNowhere() {
            assertThat(OpenRouterDecisionModel.isServedIn("openai/gpt-4o", OpenRouterRegion.GLOBAL)).isFalse();
        }

        static Stream<Arguments> requestRegions() {
            return Stream.of(
                    arguments(OpenRouterRegion.GLOBAL, OpenRouterRegion.GLOBAL, null),
                    arguments(OpenRouterRegion.GLOBAL, OpenRouterRegion.UNKNOWN, null),
                    arguments(OpenRouterRegion.UNKNOWN, OpenRouterRegion.UNKNOWN, null),
                    arguments(OpenRouterRegion.GLOBAL, OpenRouterRegion.EU, OpenRouterRegion.EU),
                    arguments(OpenRouterRegion.EU, OpenRouterRegion.GLOBAL, OpenRouterRegion.EU),
                    arguments(OpenRouterRegion.US, OpenRouterRegion.UNKNOWN, OpenRouterRegion.US),
                    arguments(OpenRouterRegion.EU, OpenRouterRegion.US, OpenRouterRegion.EU));
        }

        @ParameterizedTest(name = "decisions {0}, chat {1} -> {2}")
        @MethodSource("requestRegions")
        void findsTheFirstRegionalHostThatDoesNotServeJev(OpenRouterRegion decisionsRegion,
                OpenRouterRegion chatRegion, OpenRouterRegion expected) {
            assertThat(OpenRouterDecisionModel.findUnservedRegion("typesafe/jev-1.13", decisionsRegion, chatRegion))
                    .isEqualTo(Optional.ofNullable(expected));
        }

        static Stream<Arguments> regionalRefusals() {
            return Stream.of(
                    arguments("~typesafe/jev-latest", OpenRouterRegion.EU, Reason.JEV_NOT_IN_OPEN_ROUTER_EU),
                    arguments("~typesafe/jev-latest", OpenRouterRegion.US, Reason.JEV_NOT_IN_OPEN_ROUTER_US),
                    arguments("typesafe/jev-1.13", OpenRouterRegion.EU, Reason.JEV_NOT_IN_OPEN_ROUTER_EU),
                    arguments("typesafe/jev-1.13", OpenRouterRegion.US, Reason.JEV_NOT_IN_OPEN_ROUTER_US),
                    arguments("google/gemini-decision-1", OpenRouterRegion.EU,
                            Reason.GEMINI_DECISION_1_NOT_IN_OPEN_ROUTER_EU),
                    arguments("google/gemini-decision-1", OpenRouterRegion.US,
                            Reason.GEMINI_DECISION_1_NOT_IN_OPEN_ROUTER_US));
        }

        @ParameterizedTest
        @MethodSource("regionalRefusals")
        void namesTheRegionInTheRefusal(String model, OpenRouterRegion region, Reason expectedReason) {
            assertThat(OpenRouterDecisionModel.refusalIn(model, region)).isEqualTo(expectedReason);
        }

        static Stream<Arguments> invalidRefusals() {
            return Stream.of(
                    arguments("typesafe/jev-1.13", OpenRouterRegion.GLOBAL),
                    arguments("typesafe/jev-1.13", OpenRouterRegion.UNKNOWN),
                    arguments("unknown-model", OpenRouterRegion.EU));
        }

        @ParameterizedTest
        @MethodSource("invalidRefusals")
        void rejectsInvalidRefusals(String model, OpenRouterRegion region) {
            assertThatThrownBy(() -> OpenRouterDecisionModel.refusalIn(model, region))
                    .isExactlyInstanceOf(IllegalArgumentException.class);
        }
    }
}

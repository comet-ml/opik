package com.comet.opik.infrastructure.llm;

import io.dropwizard.jersey.validation.Validators;
import io.dropwizard.util.Duration;
import jakarta.validation.Validator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.net.URI;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Vertex AI Client Config Validation Test")
class VertexAIClientConfigTest {

    private final Validator validator = Validators.newValidator();

    private static VertexAIClientConfig config(Duration expireAfterAccess) {
        return VertexAIClientConfig.builder()
                .scope("https://www.googleapis.com/auth/cloud-platform")
                .multiRegionApiEndpoints(Map.of())
                .labels(Map.of("origin", "opik"))
                .tokenUris(Set.of(URI.create("https://oauth2.googleapis.com/token")))
                .credentialsCacheExpireAfterAccess(expireAfterAccess)
                .tokenCacheRefreshFraction(0.25)
                .tokenCacheMinRefreshAhead(Duration.minutes(5))
                .build();
    }

    @ParameterizedTest(name = "expireAfterAccess={0}")
    @MethodSource
    @DisplayName("the credentials cache expiry is accepted from 1 second up to 1 day")
    void expireAfterAccessWithinItsBoundsPasses(Duration expireAfterAccess) {
        assertThat(validator.validate(config(expireAfterAccess))).isEmpty();
    }

    static Stream<Duration> expireAfterAccessWithinItsBoundsPasses() {
        return Stream.of(Duration.seconds(1), Duration.minutes(15), Duration.days(1));
    }

    @ParameterizedTest(name = "expireAfterAccess={0}")
    @MethodSource
    @DisplayName("a credentials cache expiry outside its bounds fails startup")
    void expireAfterAccessPastItsBoundsFails(Duration expireAfterAccess) {
        assertThat(validator.validate(config(expireAfterAccess)))
                .extracting(violation -> violation.getPropertyPath().toString())
                .containsExactly("credentialsCacheExpireAfterAccess");
    }

    static Stream<Duration> expireAfterAccessPastItsBoundsFails() {
        return Stream.of(Duration.milliseconds(999), Duration.hours(25));
    }

    @ParameterizedTest(name = "minRefreshAhead={0}")
    @MethodSource
    @DisplayName("the token's minimum refresh-ahead is accepted from the auth library's margin up to 30 minutes")
    void minRefreshAheadWithinItsBoundsPasses(Duration minRefreshAhead) {
        var config = config(Duration.minutes(15)).toBuilder()
                .tokenCacheMinRefreshAhead(minRefreshAhead)
                .build();

        assertThat(validator.validate(config)).isEmpty();
    }

    static Stream<Duration> minRefreshAheadWithinItsBoundsPasses() {
        return Stream.of(Duration.seconds(225), Duration.minutes(5), Duration.minutes(30));
    }

    /** Below the auth library's 3m45s refresh margin, a refreshing pod would be handed back the expiring token. */
    @ParameterizedTest(name = "minRefreshAhead={0}")
    @MethodSource
    @DisplayName("a minimum refresh-ahead outside its bounds fails startup")
    void minRefreshAheadPastItsBoundsFails(Duration minRefreshAhead) {
        var config = config(Duration.minutes(15)).toBuilder()
                .tokenCacheMinRefreshAhead(minRefreshAhead)
                .build();

        assertThat(validator.validate(config))
                .extracting(violation -> violation.getPropertyPath().toString())
                .containsExactly("tokenCacheMinRefreshAhead");
    }

    static Stream<Duration> minRefreshAheadPastItsBoundsFails() {
        return Stream.of(Duration.seconds(224), Duration.seconds(1801));
    }

    @ParameterizedTest(name = "{0}={1}")
    @MethodSource
    @DisplayName("a label that meets Google's contract is accepted")
    void labelWithinTheContractPasses(String key, String value) {
        var config = config(Duration.minutes(15)).toBuilder().labels(Map.of(key, value)).build();

        assertThat(validator.validate(config)).isEmpty();
    }

    static Stream<Arguments> labelWithinTheContractPasses() {
        return Stream.of(
                Arguments.of("origin", "opik"),
                Arguments.of("cost_center", "ml-platform-2"),
                Arguments.of("a", ""),
                Arguments.of("k".repeat(63), "v".repeat(63)));
    }

    @ParameterizedTest(name = "{0}={1}")
    @MethodSource
    @DisplayName("a label Google would reject fails startup")
    void labelOutsideTheContractFails(String key, String value) {
        var config = config(Duration.minutes(15)).toBuilder().labels(Map.of(key, value)).build();

        assertThat(validator.validate(config)).isNotEmpty();
    }

    static Stream<Arguments> labelOutsideTheContractFails() {
        return Stream.of(
                Arguments.of("Origin", "opik"),
                Arguments.of("1origin", "opik"),
                Arguments.of("origin", "Opik"),
                Arguments.of("origin", "my team"),
                Arguments.of("k".repeat(64), "opik"),
                Arguments.of("origin", "v".repeat(64)));
    }

    @Test
    @DisplayName("more than 64 labels fail startup")
    void tooManyLabelsFail() {
        var labels = IntStream.range(0, 65).boxed()
                .collect(Collectors.toMap(index -> "key" + index, index -> "value"));

        var config = config(Duration.minutes(15)).toBuilder().labels(labels).build();

        assertThat(validator.validate(config))
                .extracting(violation -> violation.getPropertyPath().toString())
                .containsExactly("labels");
    }
}

package com.comet.opik.infrastructure;

import io.dropwizard.jersey.validation.Validators;
import io.dropwizard.util.Duration;
import jakarta.validation.Validator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;

import java.util.Optional;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Optimizations Config Test")
class OptimizationsConfigTest {

    private final Validator validator = Validators.newValidator();

    static Stream<Arguments> validLimits() {
        return Stream.of(
                Arguments.of(Duration.seconds(0), Optional.empty()),
                Arguments.of(Duration.seconds(1), Optional.of(1L)),
                Arguments.of(Duration.minutes(4), Optional.of(240L)));
    }

    @ParameterizedTest
    @MethodSource("validLimits")
    @DisplayName("a limit in range is valid, and zero sends none")
    void validLimitIsReadInSeconds(Duration limit, Optional<Long> expectedSeconds) {
        var config = OptimizationsConfig.builder().listMaxExecutionTime(limit).build();

        assertThat(validator.validate(config)).isEmpty();
        assertThat(config.listMaxExecutionSeconds()).isEqualTo(expectedSeconds);
    }

    static Stream<Duration> invalidLimits() {
        return Stream.of(Duration.milliseconds(1500), Duration.minutes(5));
    }

    @ParameterizedTest
    @NullSource
    @MethodSource("invalidLimits")
    @DisplayName("a missing limit, a fraction of a second and a limit above the maximum are rejected")
    void invalidLimitIsRejected(Duration limit) {
        var config = OptimizationsConfig.builder().listMaxExecutionTime(limit).build();

        assertThat(validator.validate(config)).hasSize(1);
    }
}

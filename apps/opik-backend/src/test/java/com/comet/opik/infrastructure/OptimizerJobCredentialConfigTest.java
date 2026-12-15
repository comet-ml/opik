package com.comet.opik.infrastructure;

import io.dropwizard.jersey.validation.Validators;
import jakarta.validation.ConstraintViolation;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class OptimizerJobCredentialConfigTest {

    private static Stream<Arguments> keys() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        String padded = Base64.getEncoder().encodeToString(bytes);
        byte[] shortBytes = new byte[16];
        new SecureRandom().nextBytes(shortBytes);
        return Stream.of(
                Arguments.of("", true),
                Arguments.of("   ", true),
                Arguments.of(padded, true),
                Arguments.of(" " + padded + "\n", true),
                // opik-python-backend decodes with strict padding, so the backend must reject what it can't read.
                Arguments.of(Base64.getEncoder().withoutPadding().encodeToString(bytes), false),
                Arguments.of(Base64.getEncoder().encodeToString(shortBytes), false),
                Arguments.of("not base64!", false));
    }

    @ParameterizedTest
    @MethodSource("keys")
    void acceptsOnlyAnEmptyKeyOrPaddedBase64Of32Bytes(String key, boolean valid) {
        var config = new OptimizerJobCredentialConfig();
        config.setKey(key);

        var violatedProperties = Validators.newValidator().validate(config).stream()
                .map(ConstraintViolation::getPropertyPath)
                .map(Object::toString)
                .toList();

        if (valid) {
            assertThat(violatedProperties).isEmpty();
        } else {
            assertThat(violatedProperties).containsExactly("keyValid");
        }
    }
}

package com.comet.opik.api.validation;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class Base64KeyValidatorTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    private record Target(@Base64Key(bytes = 32) String key) {
    }

    static Stream<Arguments> keys() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        String padded = Base64.getEncoder().encodeToString(bytes);
        byte[] shortBytes = new byte[16];
        new SecureRandom().nextBytes(shortBytes);
        return Stream.of(
                arguments("unset", null, true),
                arguments("empty", "", true),
                arguments("blank", "   ", true),
                arguments("padded base64 of 32 bytes", padded, true),
                arguments("padded, surrounded by whitespace", " " + padded + "\n", true),
                // opik-python-backend decodes with strict padding, so the backend must reject what it can't read.
                arguments("unpadded", Base64.getEncoder().withoutPadding().encodeToString(bytes), false),
                arguments("16 bytes", Base64.getEncoder().encodeToString(shortBytes), false),
                arguments("not base64", "not base64!", false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("keys")
    void emptyOrCanonicalPaddedBase64OfTheGivenLength(String description, String key, boolean valid) {
        assertThat(VALIDATOR.validate(new Target(key)).isEmpty()).isEqualTo(valid);
    }
}

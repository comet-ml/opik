package com.comet.opik.infrastructure.redis;

import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;
import org.redisson.client.RedisException;

import static org.assertj.core.api.Assertions.assertThat;

class RedisErrorsTest {

    @Test
    void sanitizedKeepsRootStackTraceButNoMessageOrCause() {
        // Redisson exception messages list the command's keys, and bucket names embed the caller's API key.
        String apiKey = RandomStringUtils.secure().nextAlphanumeric(20);
        var root = new RedisException(
                "ERR user_script:1: arithmetic on a nil value, params: [{rate-limit:general_events-%s}:value]"
                        .formatted(apiKey));
        root.addSuppressed(new IllegalStateException(apiKey));
        var wrapped = new IllegalStateException("Retries exhausted: " + apiKey, root);

        Throwable actual = RedisErrors.sanitized(wrapped);

        assertThat(actual.getMessage()).isEqualTo(RedisException.class.getName());
        assertThat(actual.getCause()).isNull();
        assertThat(actual.getSuppressed()).isEmpty();
        assertThat(actual.getStackTrace()).isEqualTo(root.getStackTrace());
    }

    @Test
    void typeIsTheRootCausesSimpleName() {
        var wrapped = new IllegalStateException("Retries exhausted", new RedisException("ERR"));

        assertThat(RedisErrors.type(wrapped)).isEqualTo("RedisException");
    }
}

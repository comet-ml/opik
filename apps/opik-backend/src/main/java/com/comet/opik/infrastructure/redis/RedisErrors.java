package com.comet.opik.infrastructure.redis;

import com.google.common.base.Throwables;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

/**
 * Redisson's exception messages list the command's keys, and keys embed caller identifiers that must not reach the
 * logs, such as a credential digest, a workspace id or a client IP in a rate limiter's bucket name. A Redis error is
 * logged by its root cause's type and stack frames (class, method, line; no data) only.
 */
@UtilityClass
public class RedisErrors {

    public static String type(@NonNull Throwable error) {
        return Throwables.getRootCause(error).getClass().getSimpleName();
    }

    public static Throwable sanitized(@NonNull Throwable error) {
        return new SanitizedRedisException(Throwables.getRootCause(error));
    }

    private static final class SanitizedRedisException extends RuntimeException {

        SanitizedRedisException(Throwable root) {
            // No cause and no suppressed exceptions: their messages could carry the keys.
            super(root.getClass().getName(), null, false, true);
            setStackTrace(root.getStackTrace());
        }
    }
}

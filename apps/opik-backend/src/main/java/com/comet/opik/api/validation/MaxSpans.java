package com.comet.opik.api.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Caps an OTLP export at the spans {@code /v1/private/spans/batch} accepts. A larger one would also ask the rate
 * limiter for more events than a bucket holds, which it can't answer.
 */
@Documented
@Constraint(validatedBy = MaxSpansValidator.class)
@Target({ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
public @interface MaxSpans {

    int MAX = 1000;
    String MESSAGE = "carries too many spans, max '" + MAX + "'";

    String message() default MESSAGE;
    Class<?>[] groups() default {};
    Class<? extends Payload>[] payload() default {};
}

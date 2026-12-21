package com.comet.opik.api.validation;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Validates that the annotated string, when not blank, is canonical padded base64 that decodes to exactly
 * {@link #bytes()} bytes. Blank passes, so an optional key can stay unset.
 */
@Documented
@Constraint(validatedBy = Base64KeyValidator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
public @interface Base64Key {
    String message() default "must be empty or the padded base64 of {bytes} bytes";

    int bytes();

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}

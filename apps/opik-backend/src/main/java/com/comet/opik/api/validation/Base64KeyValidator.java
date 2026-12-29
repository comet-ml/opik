package com.comet.opik.api.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import org.apache.commons.lang3.StringUtils;

import java.util.Base64;

public class Base64KeyValidator implements ConstraintValidator<Base64Key, String> {

    private volatile int bytes;

    @Override
    public void initialize(Base64Key constraintAnnotation) {
        bytes = constraintAnnotation.bytes();
    }

    @Override
    public boolean isValid(String key, ConstraintValidatorContext context) {
        if (StringUtils.isBlank(key)) {
            return true;
        }
        // Canonical (padded) base64 only: Java's decoder accepts unpadded input, Python's strict decoding doesn't.
        String encoded = key.strip();
        try {
            byte[] decoded = Base64.getDecoder().decode(encoded);
            return decoded.length == bytes && Base64.getEncoder().encodeToString(decoded).equals(encoded);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }
}

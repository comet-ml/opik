package com.comet.opik.api.validation;

import com.comet.opik.infrastructure.ratelimit.RateLimitEnforcer;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

public class MaxSpansValidator implements ConstraintValidator<MaxSpans, ExportTraceServiceRequest> {

    @Override
    public boolean isValid(ExportTraceServiceRequest value, ConstraintValidatorContext context) {
        return value == null || RateLimitEnforcer.countSpans(value) <= MaxSpans.MAX;
    }
}

package com.comet.opik.infrastructure;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Builder;

@Builder(toBuilder = true)
public record TemplateConfig(@Min(1) @Max(50_000_000) int maxRenderedChars) {
}

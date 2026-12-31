package com.comet.opik.domain;

import lombok.Builder;
import lombok.NonNull;

import javax.annotation.Nullable;

import java.util.UUID;

/** A stored span's place in its trace's tree, and whether it carries token usage. */
@Builder(toBuilder = true)
record SpanUsageNode(@NonNull UUID id, @Nullable UUID parentSpanId, boolean hasUsage) {
}

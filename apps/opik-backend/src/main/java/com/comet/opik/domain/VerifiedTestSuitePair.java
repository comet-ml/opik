package com.comet.opik.domain;

import lombok.Builder;
import lombok.NonNull;

import java.util.UUID;

@Builder(toBuilder = true)
record VerifiedTestSuitePair(@NonNull ExperimentPair pair, @NonNull UUID versionId) {
}

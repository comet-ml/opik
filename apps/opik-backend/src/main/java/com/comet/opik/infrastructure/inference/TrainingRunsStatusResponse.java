package com.comet.opik.infrastructure.inference;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Builder;
import lombok.NonNull;

import java.util.List;

/** The runs found, in no guaranteed order; a run the service doesn't know, or another deployment's, is left out. */
@Builder(toBuilder = true)
@JsonIgnoreProperties(ignoreUnknown = true)
public record TrainingRunsStatusResponse(@NonNull List<TrainingRunView> runs) {
}

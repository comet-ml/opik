package com.comet.opik.domain;

import com.comet.opik.api.Project;
import lombok.Builder;
import lombok.NonNull;

import java.util.UUID;

/**
 * The two fields ingestion reads from a project: its id, bound to every trace and span, and its name.
 */
@Builder(toBuilder = true)
public record ProjectIdName(@NonNull UUID id, @NonNull String name) {

    public static ProjectIdName from(@NonNull Project project) {
        return ProjectIdName.builder().id(project.id()).name(project.name()).build();
    }
}

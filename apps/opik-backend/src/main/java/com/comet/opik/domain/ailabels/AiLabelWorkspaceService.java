package com.comet.opik.domain.ailabels;

import com.comet.opik.domain.ProjectService;
import com.comet.opik.infrastructure.AiLabelsConfig;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;

import java.util.List;

/**
 * Which workspaces ai-labels runs for: the one place that decides it, from {@code aiLabels.enabledWorkspaces}
 * ({@code AI_LABELS_ENABLED_WORKSPACES}). {@code aiLabels.enabled} isn't checked here: it decides whether the job is
 * scheduled at all.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class AiLabelWorkspaceService {

    /** The entry that enables every workspace, those created later included. */
    private static final String EVERY_WORKSPACE = "*";

    private final @NonNull @Config("aiLabels") AiLabelsConfig config;
    private final @NonNull ProjectService projectService;

    /** The enabled workspaces, sorted. Reads MySQL only when every workspace is enabled. */
    public List<String> enabledWorkspaceIds() {
        return everyWorkspace()
                ? projectService.findWorkspaceIds()
                : config.getEnabledWorkspaces().stream().sorted().toList();
    }

    /** Reads the config only. */
    public boolean isEnabled(@NonNull String workspaceId) {
        return everyWorkspace() || config.getEnabledWorkspaces().contains(workspaceId);
    }

    private boolean everyWorkspace() {
        return config.getEnabledWorkspaces().contains(EVERY_WORKSPACE);
    }
}

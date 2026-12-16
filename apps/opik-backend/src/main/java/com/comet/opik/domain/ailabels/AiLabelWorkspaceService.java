package com.comet.opik.domain.ailabels;

import com.comet.opik.domain.ProjectService;
import com.comet.opik.infrastructure.AiLabelsConfig;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import ru.vyarus.dropwizard.guice.module.yaml.bind.Config;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.util.List;

import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;

/**
 * Which workspaces ai-labels runs for: the one place that decides it, from {@code aiLabels.enabledWorkspaces}
 * ({@code AI_LABELS_ENABLED_WORKSPACES}). {@code aiLabels.enabled} isn't checked here: it decides whether the job is
 * scheduled at all.
 */
@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class AiLabelWorkspaceService {

    /** The entry that enables every workspace, those created later included. */
    private static final String EVERY_WORKSPACE = "*";

    private final @NonNull @Config("aiLabels") AiLabelsConfig config;
    private final @NonNull ProjectService projectService;
    private final @NonNull TransactionTemplate template;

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

    /**
     * Warns when workspaces enabled in {@code ai_label_workspaces}, the opt-in of earlier versions, aren't in the config,
     * so an upgrade that missed the setting shows in the logs. Never throws: it runs at startup.
     */
    public void warnAboutUnlistedRows() {
        if (everyWorkspace()) {
            return;
        }
        try {
            var unlisted = template.inTransaction(READ_ONLY,
                    handle -> handle.attach(AiLabelWorkspaceDAO.class).enabledWorkspaceIds())
                    .stream()
                    .filter(workspaceId -> !isEnabled(workspaceId))
                    .count();
            if (unlisted > 0) {
                log.warn("ai-labels and Topics are off for workspaces enabled in ai_label_workspaces but missing from "
                        + "AI_LABELS_ENABLED_WORKSPACES, count '{}'", unlisted);
            }
        } catch (RuntimeException exception) {
            log.warn("Failed to compare ai_label_workspaces with AI_LABELS_ENABLED_WORKSPACES", exception);
        }
    }

    private boolean everyWorkspace() {
        return config.getEnabledWorkspaces().contains(EVERY_WORKSPACE);
    }
}

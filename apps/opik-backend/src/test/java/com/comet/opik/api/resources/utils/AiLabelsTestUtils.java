package com.comet.opik.api.resources.utils;

import com.comet.opik.infrastructure.AiLabelsConfig;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

import java.util.HashSet;
import java.util.Set;

@UtilityClass
public class AiLabelsTestUtils {

    /** Adds the workspace to aiLabels.enabledWorkspaces, or removes it, as a Helm change would. The others stay. */
    public static void setEnabled(@NonNull AiLabelsConfig config, @NonNull String workspaceId, boolean enabled) {
        var workspaces = new HashSet<>(config.getEnabledWorkspaces());
        if (enabled) {
            workspaces.add(workspaceId);
        } else {
            workspaces.remove(workspaceId);
        }
        config.setEnabledWorkspaces(Set.copyOf(workspaces));
    }
}

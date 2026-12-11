package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.events.ProjectsDeleted;
import com.comet.opik.domain.DashboardService;
import com.google.common.eventbus.Subscribe;
import jakarta.inject.Inject;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import ru.vyarus.dropwizard.guice.module.installer.feature.eager.EagerSingleton;

@EagerSingleton
@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class InsightsViewsProjectsDeletedListener {

    private final @NonNull DashboardService dashboardService;

    @Subscribe
    public void onProjectsDeleted(@NonNull ProjectsDeleted event) {
        try {
            dashboardService.deleteInsightsViewsByProjectIds(event.workspaceId(), event.projectIds());
        } catch (RuntimeException exception) {
            log.error("Failed to delete the insights views of deleted projects, workspace '{}', project count '{}'",
                    event.workspaceId(), event.projectIds().size(), exception);
        }
    }
}

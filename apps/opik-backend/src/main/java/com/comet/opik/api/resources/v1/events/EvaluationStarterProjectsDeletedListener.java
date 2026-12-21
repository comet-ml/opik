package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.events.ProjectsDeleted;
import com.comet.opik.domain.EvaluationStarterService;
import com.google.common.eventbus.Subscribe;
import jakarta.inject.Inject;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import ru.vyarus.dropwizard.guice.module.installer.feature.eager.EagerSingleton;

@EagerSingleton
@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class EvaluationStarterProjectsDeletedListener {

    private final @NonNull EvaluationStarterService evaluationStarterService;

    @Subscribe
    public void onProjectsDeleted(@NonNull ProjectsDeleted event) {
        try {
            evaluationStarterService.deleteByProjectIds(event.workspaceId(), event.projectIds());
        } catch (RuntimeException exception) {
            log.error(
                    "Failed to delete the evaluation starter builds of deleted projects, workspace '{}', project count '{}'",
                    event.workspaceId(), event.projectIds().size(), exception);
        }
    }
}

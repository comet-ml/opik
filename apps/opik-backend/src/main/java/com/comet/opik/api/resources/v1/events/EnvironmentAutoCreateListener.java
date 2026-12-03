package com.comet.opik.api.resources.v1.events;

import com.comet.opik.api.Trace;
import com.comet.opik.api.events.TracesCreated;
import com.comet.opik.domain.EnvironmentService;
import com.google.common.eventbus.Subscribe;
import jakarta.inject.Inject;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import ru.vyarus.dropwizard.guice.module.installer.feature.eager.EagerSingleton;

import java.util.Set;
import java.util.stream.Collectors;

@EagerSingleton
@Slf4j
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class EnvironmentAutoCreateListener {

    private final @NonNull EnvironmentService environmentService;

    @Subscribe
    public void onTracesCreated(@NonNull TracesCreated event) {
        Set<String> names = event.traces().stream()
                .map(Trace::environment)
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.toSet());

        if (names.isEmpty()) {
            return;
        }

        // Blocks on the event bus's own virtual thread. Running this on boundedElastic deadlocked that pool under a
        // burst of batches: bulkCreate waits for an insert that needs a thread from the same pool (OPIK-9508)
        try {
            environmentService.bulkCreate(names, event.workspaceId(), event.userName());
        } catch (Exception exception) {
            log.error("Failed to auto-create environments for workspace_id '{}'", event.workspaceId(), exception);
        }
    }
}

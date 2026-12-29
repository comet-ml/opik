package com.comet.opik.infrastructure.bi;

import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.bi.ActiveClientsService.ClientType;
import com.comet.opik.infrastructure.http.CorsFactory;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;

/**
 * Feeds {@link ActiveClientsService} from the anonymous client identifiers the SDKs and the frontend send. Only
 * while the usage report is enabled, as nothing else reads the counts.
 */
@jakarta.ws.rs.ext.Provider
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class ActiveClientsFilter implements ContainerRequestFilter {

    private final @NonNull OpikConfiguration config;
    private final @NonNull ActiveClientsService activeClientsService;

    @Override
    public void filter(ContainerRequestContext requestContext) {
        if (!config.getUsageReport().isEnabled()) {
            return;
        }

        ClientIds.sdkClientId(requestContext.getHeaderString(CorsFactory.OPIK_CLIENT_ID_HEADER))
                .ifPresent(id -> activeClientsService.record(ClientType.SDK, id.toLowerCase()));
        ClientIds.browserId(requestContext.getHeaderString(CorsFactory.OPIK_BROWSER_ID_HEADER))
                .ifPresent(id -> activeClientsService.record(ClientType.UI, id.toLowerCase()));
    }
}

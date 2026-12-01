package com.comet.opik.domain;

import com.comet.opik.api.DashboardScope;
import com.comet.opik.api.DashboardWidgetQueryRequest;
import com.comet.opik.domain.view.ViewService;
import com.comet.opik.infrastructure.CustomChartsConfig;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import jakarta.inject.Provider;
import jakarta.ws.rs.ServerErrorException;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class DashboardWidgetQueryServiceImplTest {

    @Test
    @DisplayName("a widget query is refused with 501 when Custom Charts is off, before the dashboard, a view or a query is read")
    void runSavedQuery__whenCustomChartsOff__thenNotImplemented() {
        var dashboardService = mock(DashboardService.class);
        var dashboardSavedQueryService = mock(DashboardSavedQueryService.class);
        var viewService = mock(ViewService.class);
        var runner = mock(DashboardWidgetQueryRunner.class);
        var concurrencyLimiter = mock(FreeFormSqlConcurrencyLimiter.class);
        @SuppressWarnings("unchecked")
        Provider<RequestContext> requestContext = mock(Provider.class);
        var serviceToggles = new ServiceTogglesConfig();
        serviceToggles.setOllieEnabled(true);
        var service = new DashboardWidgetQueryServiceImpl(dashboardService, dashboardSavedQueryService, viewService,
                runner, concurrencyLimiter, requestContext, serviceToggles, new CustomChartsConfig());

        assertThatThrownBy(() -> service.runSavedQuery(UUID.randomUUID(), DashboardScope.WORKSPACE,
                UUID.randomUUID().toString(), DashboardWidgetQueryRequest.builder().input("cost").build()))
                .isInstanceOfSatisfying(ServerErrorException.class, e -> assertThat(e.getResponse().getStatus())
                        .isEqualTo(Response.Status.NOT_IMPLEMENTED.getStatusCode()));
        verifyNoInteractions(dashboardService, dashboardSavedQueryService, viewService, runner,
                concurrencyLimiter, requestContext);
    }
}

package com.comet.opik.api.resources.v1.priv;

import com.comet.opik.api.DashboardSavedQuery;
import com.comet.opik.domain.DashboardSavedQueryService;
import com.comet.opik.infrastructure.CustomChartsConfig;
import com.comet.opik.infrastructure.ServiceTogglesConfig;
import com.comet.opik.infrastructure.auth.RequestContext;
import jakarta.ws.rs.ServerErrorException;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class DashboardSavedQueriesPublicResourceOffTest {

    private final DashboardSavedQueryService dashboardSavedQueryService = mock(DashboardSavedQueryService.class);

    static Stream<Arguments> offSwitches() {
        return Stream.of(
                arguments("Ollie off", false, true, true),
                arguments("Custom Charts off", true, false, true),
                arguments("public endpoints off", true, true, false));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("offSwitches")
    @DisplayName("with any of Ollie, Custom Charts or its public endpoints off, save and get throw 501 without touching storage")
    void saveAndGet__whenAnySwitchOff__thenNotImplemented(String description, boolean ollieEnabled,
            boolean customChartsEnabled, boolean publicEndpointsEnabled) {
        var serviceToggles = new ServiceTogglesConfig();
        serviceToggles.setOllieEnabled(ollieEnabled);
        var customCharts = new CustomChartsConfig();
        customCharts.setEnabled(customChartsEnabled);
        customCharts.setPublicEndpointsEnabled(publicEndpointsEnabled);
        var resource = new DashboardSavedQueriesPublicResource(dashboardSavedQueryService, serviceToggles,
                customCharts, () -> RequestContext.builder().build());

        var query = DashboardSavedQuery.builder().sql("SELECT toJSONString(map('ok', 1)) AS result").build();
        assertThatThrownBy(() -> resource.save(query, mock(UriInfo.class)))
                .isInstanceOfSatisfying(ServerErrorException.class, error -> assertThat(error.getResponse().getStatus())
                        .isEqualTo(Response.Status.NOT_IMPLEMENTED.getStatusCode()));
        assertThatThrownBy(() -> resource.get(UUID.randomUUID()))
                .isInstanceOfSatisfying(ServerErrorException.class, error -> assertThat(error.getResponse().getStatus())
                        .isEqualTo(Response.Status.NOT_IMPLEMENTED.getStatusCode()));
        verifyNoInteractions(dashboardSavedQueryService);
    }
}

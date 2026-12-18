package com.comet.opik.api.error;

import com.clickhouse.client.ClickHouseException;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.db.ClickHouseErrorCodes;
import com.comet.opik.infrastructure.metrics.HttpErrorMetrics;
import jakarta.inject.Provider;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Request;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("OpikGenericExceptionMapper Unit Test")
class OpikGenericExceptionMapperTest {

    @Mock
    private HttpErrorMetrics errorMetrics;
    @Mock
    private Provider<RequestContext> requestContext;
    @Mock
    private Provider<Request> request;
    @Mock
    private Provider<UriInfo> uriInfoProvider;
    @Mock
    private UriInfo uriInfo;

    @Test
    @DisplayName("records the uncaught error and delegates to the 500 rendering")
    void recordsAndReturns500() {
        when(uriInfoProvider.get()).thenReturn(uriInfo);
        var mapper = new OpikGenericExceptionMapper(errorMetrics, requestContext, request, uriInfoProvider);
        var exception = new IllegalStateException("unexpected");

        var response = mapper.toResponse(exception);

        assertThat(response.getStatus()).isEqualTo(Response.Status.INTERNAL_SERVER_ERROR.getStatusCode());
        verify(errorMetrics).record(exception, request, uriInfo, requestContext);
    }

    @Test
    @DisplayName("a ClickHouse query stopped by its time limit answers 503 with Retry-After")
    void clickHouseTimeoutReturns503WithRetryAfter() {
        when(uriInfoProvider.get()).thenReturn(uriInfo);
        var mapper = new OpikGenericExceptionMapper(errorMetrics, requestContext, request, uriInfoProvider);
        var exception = new RuntimeException(
                new ClickHouseException(ClickHouseErrorCodes.TIMEOUT_EXCEEDED, "Timeout exceeded", null));

        var response = mapper.toResponse(exception);

        assertThat(response.getStatus()).isEqualTo(Response.Status.SERVICE_UNAVAILABLE.getStatusCode());
        assertThat(response.getHeaderString(HttpHeaders.RETRY_AFTER))
                .isEqualTo(OpikGenericExceptionMapper.RETRY_AFTER_SECONDS);
        assertThat(response.getEntity())
                .isEqualTo(new ErrorMessage(List.of("The query took too long; retry shortly")));
        verify(errorMetrics).record(exception, request, uriInfo, requestContext);
    }
}

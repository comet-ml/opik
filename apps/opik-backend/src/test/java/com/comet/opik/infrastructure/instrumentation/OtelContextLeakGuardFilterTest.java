package com.comet.opik.infrastructure.instrumentation;

import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@DisplayName("OtelContextLeakGuardFilter")
class OtelContextLeakGuardFilterTest {

    private static final ContextKey<String> LEAKED = ContextKey.named("leaked");

    @Test
    @DisplayName("a request that leaves its scope open does not leave its context on the thread")
    void doFilter_whenChainLeavesScopeOpen_restoresStartingContext() throws Exception {
        var expected = Context.current();
        FilterChain leakingChain = (request, response) -> Context.current().with(LEAKED, "value").makeCurrent();

        new OtelContextLeakGuardFilter().doFilter(
                mock(HttpServletRequest.class), mock(HttpServletResponse.class), leakingChain);

        assertThat(Context.current()).isEqualTo(expected);
    }
}

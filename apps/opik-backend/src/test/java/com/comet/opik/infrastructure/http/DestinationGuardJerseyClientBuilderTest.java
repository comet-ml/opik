package com.comet.opik.infrastructure.http;

import com.codahale.metrics.MetricRegistry;
import com.comet.opik.TestConfigUtils;
import com.comet.opik.api.resources.utils.WireMockUtils;
import com.comet.opik.infrastructure.net.DestinationGuard;
import com.comet.opik.infrastructure.net.DestinationGuardDns;
import com.comet.opik.infrastructure.net.DestinationGuardDnsResolver;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.Response;
import org.apache.hc.client5.http.HttpRoute;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.core5.http.HttpHost;
import org.apache.http.HttpStatus;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The shared client applies a request's destination guard at connect time and leaves other requests alone. The mock
 * server is on loopback, which the strict guard refuses, so no pre-flight check is involved here. Each test gets its
 * own client, so no test starts with connections another one left in the pool.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Destination guard on the shared Jersey client")
class DestinationGuardJerseyClientBuilderTest {

    private static final DestinationGuard STRICT = DestinationGuard.builder()
            .mode(DestinationGuard.Mode.STRICT)
            .scheme(DestinationGuard.Scheme.PLAINTEXT_OR_TLS)
            .build();

    private final WireMockUtils.WireMockRuntime wireMock = WireMockUtils.startWireMock();
    // the builder has no Dropwizard environment, so the client's threads come from here, as in TestHttpClientUtils
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        var thread = new Thread(runnable);
        thread.setDaemon(true);
        return thread;
    });

    private Client client;
    private PoolingHttpClientConnectionManager pool;
    private String path;
    private String body;

    @BeforeEach
    void setUp() {
        var builder = new DestinationGuardJerseyClientBuilder(new MetricRegistry(), built -> pool = built);
        client = HttpModule.buildClient(builder.using(executor), TestConfigUtils.loadConfigTest().getJerseyClient());
        path = "/" + UUID.randomUUID();
        body = UUID.randomUUID().toString();
        wireMock.server().stubFor(any(urlPathEqualTo(path))
                .willReturn(aResponse().withStatus(HttpStatus.SC_OK).withBody(body)));
    }

    @AfterEach
    void tearDown() {
        client.close();
    }

    @AfterAll
    void tearDownAll() {
        wireMock.server().stop();
        executor.shutdownNow();
    }

    /** How a request is sent. */
    private enum Call {
        SYNC_GET(Invocation.Builder::get),
        ASYNC_GET(builder -> builder.async().get().get()),
        ASYNC_POST(builder -> builder.async().post(Entity.json("{}")).get());

        private final Send send;

        Call(Send send) {
            this.send = send;
        }

        @FunctionalInterface
        private interface Send {
            Response send(Invocation.Builder builder) throws Exception;
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"localhost", "127.0.0.1"})
    @DisplayName("a guarded request isn't connected to a refused address, and the next unguarded one is")
    void refusesGuardedRequestOnly(String host) {
        var url = url(host);

        assertThatThrownBy(() -> client.target(url)
                .request()
                .property(DestinationGuardDnsResolver.PROPERTY, STRICT)
                .get()
                .close())
                .isExactlyInstanceOf(ProcessingException.class)
                .matches(DestinationGuardDns::isRefused);
        var actualRequests = wireMock.server().findAll(anyRequestedFor(urlPathEqualTo(path)));
        assertThat(actualRequests).isEmpty();

        try (var response = client.target(url).request().get()) {
            assertOk(response);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"localhost", "127.0.0.1"})
    @DisplayName("an async guarded request isn't connected to a refused address")
    void refusesAsyncGuardedRequest(String host) {
        var future = client.target(url(host))
                .request()
                .property(DestinationGuardDnsResolver.PROPERTY, STRICT)
                .async()
                .get();

        assertThatThrownBy(future::get)
                .isExactlyInstanceOf(ExecutionException.class)
                .matches(DestinationGuardDns::isRefused);
        var actualRequests = wireMock.server().findAll(anyRequestedFor(urlPathEqualTo(path)));
        assertThat(actualRequests).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(Call.class)
    @DisplayName("requests reuse idle connections opened under the same guard, and only those")
    void reusesConnectionsOfTheSameGuard(Call call) throws Exception {
        var relaxed = STRICT.toBuilder().mode(DestinationGuard.Mode.RELAXED).build();
        var url = url("localhost");

        for (int i = 0; i < 2; i++) {
            try (var response = call.send.send(client.target(url).request())) {
                assertOk(response);
            }
            try (var response = call.send.send(client.target(url)
                    .request()
                    .property(DestinationGuardDnsResolver.PROPERTY, relaxed))) {
                assertOk(response);
            }
        }

        var actualStats = pool.getStats(new HttpRoute(new HttpHost("http", "localhost", wireMock.server().port())));
        assertThat(actualStats.getAvailable()).isEqualTo(2);
        assertThat(actualStats.getLeased()).isZero();
    }

    @Test
    @DisplayName("an unguarded request and one whose guard allows the address connect as usual")
    void connectsAllowedRequests() {
        var relaxed = STRICT.toBuilder().mode(DestinationGuard.Mode.RELAXED).build();

        try (var response = client.target(url("localhost")).request().get()) {
            assertOk(response);
        }
        try (var response = client.target(url("localhost"))
                .request()
                .property(DestinationGuardDnsResolver.PROPERTY, relaxed)
                .get()) {
            assertOk(response);
        }
    }

    private String url(String host) {
        return "http://%s:%d%s".formatted(host, wireMock.server().port(), path);
    }

    private void assertOk(Response response) {
        var actualStatus = response.getStatus();
        var actualBody = response.readEntity(String.class);

        assertThat(actualStatus).isEqualTo(HttpStatus.SC_OK);
        assertThat(actualBody).isEqualTo(body);
    }
}

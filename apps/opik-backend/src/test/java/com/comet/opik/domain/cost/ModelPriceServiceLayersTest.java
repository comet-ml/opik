package com.comet.opik.domain.cost;

import com.comet.opik.domain.IdGenerator;
import com.comet.opik.infrastructure.FeatureFlags;
import com.comet.opik.infrastructure.ModelPricesConfig;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.auth.OrganizationResolver;
import com.comet.opik.infrastructure.auth.RequestContext;
import com.comet.opik.infrastructure.metrics.ErrorMetricsResolver;
import io.opentelemetry.api.common.Attributes;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.RandomUtils;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import reactor.util.context.Context;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ModelPriceServiceLayersTest {

    private final TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);
    private final OrganizationResolver organizationResolver = mock(OrganizationResolver.class);
    private final Duration loadTimeout = Duration.ofMillis(RandomUtils.secure().randomLong(100, 30_000));

    private ModelPriceService service(boolean enabled) {
        var configuration = new OpikConfiguration();
        configuration.getServiceToggles().setModelPricesEnabled(enabled);
        var config = new ModelPricesConfig();
        config.setLoadTimeout(io.dropwizard.util.Duration.milliseconds(loadTimeout.toMillis()));
        return new ModelPriceServiceImpl(transactionTemplate, mock(IdGenerator.class), organizationResolver,
                new FeatureFlags(configuration), config);
    }

    @Test
    void queryTimeoutIsTheLoadTimeoutInWholeSecondsAndAtLeastOne() {
        assertThat(ModelPriceServiceImpl.queryTimeoutSeconds(Duration.ofMillis(100))).isEqualTo(1);
        assertThat(ModelPriceServiceImpl.queryTimeoutSeconds(Duration.ofSeconds(1))).isEqualTo(1);
        assertThat(ModelPriceServiceImpl.queryTimeoutSeconds(Duration.ofMillis(1_001))).isEqualTo(2);
        assertThat(ModelPriceServiceImpl.queryTimeoutSeconds(Duration.ofSeconds(30))).isEqualTo(30);
    }

    @Test
    void switchedOffPricesWithBuiltInOnlyWithoutLookingAnythingUp() {
        assertThat(service(false).layersFor().block()).isSameAs(PriceLayers.BUILT_IN_ONLY);

        verifyNoInteractions(organizationResolver, transactionTemplate);
    }

    @Test
    void slowLoadPricesWithBuiltInAfterTheTimeout() {
        when(organizationResolver.organizationIdOrError()).thenReturn(Mono.never());
        var service = service(true);

        StepVerifier.withVirtualTime(service::layersFor)
                .expectSubscription()
                .expectNoEvent(loadTimeout.minusMillis(1))
                .thenAwait(Duration.ofMillis(1))
                .expectNext(PriceLayers.LOAD_FAILED)
                .verifyComplete();
    }

    @Test
    void loadFailureWithABlankWorkspaceNameIsLabelledWithTheWorkspaceId() {
        var workspaceId = RandomStringUtils.secure().nextAlphanumeric(10);

        var attributes = ModelPriceServiceImpl.loadFailureAttributes(new IllegalStateException("down"),
                Context.of(RequestContext.WORKSPACE_ID, workspaceId, RequestContext.WORKSPACE_NAME, ""));

        assertThat(attributes).isEqualTo(Attributes.of(
                ErrorMetricsResolver.WORKSPACE_ID_KEY, workspaceId,
                ErrorMetricsResolver.WORKSPACE_NAME_KEY, workspaceId,
                ErrorMetricsResolver.ERROR_TYPE_KEY, "IllegalStateException"));
    }

    @Test
    void loadFailureWithoutAWorkspaceIsLabelledUnknown() {
        var attributes = ModelPriceServiceImpl.loadFailureAttributes(new IllegalStateException("down"),
                Context.empty());

        assertThat(attributes).isEqualTo(Attributes.of(
                ErrorMetricsResolver.WORKSPACE_ID_KEY, ErrorMetricsResolver.UNKNOWN,
                ErrorMetricsResolver.WORKSPACE_NAME_KEY, ErrorMetricsResolver.UNKNOWN,
                ErrorMetricsResolver.ERROR_TYPE_KEY, "IllegalStateException"));
    }
}

package com.comet.opik.infrastructure;

import com.comet.opik.domain.topics.TopicsMetrics;
import com.google.inject.Provides;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.metrics.Meter;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import ru.vyarus.dropwizard.guice.module.support.DropwizardAwareModule;

import java.security.SecureRandom;
import java.time.Clock;

public class ConfigurationModule extends DropwizardAwareModule<OpikConfiguration> {

    @Override
    protected void configure() {
        var batchOperationsConfig = configuration(BatchOperationsConfig.class);
        var workspaceSettings = configuration(WorkspaceSettings.class);
        var webhookConfig = configuration(WebhookConfig.class);
        var serviceTogglesConfig = configuration(ServiceTogglesConfig.class);

        bind(BatchOperationsConfig.class).toInstance(batchOperationsConfig);
        bind(WorkspaceSettings.class).toInstance(workspaceSettings);
        bind(WebhookConfig.class).toInstance(webhookConfig);
        bind(ServiceTogglesConfig.class).toInstance(serviceTogglesConfig);

        var localRunnerConfig = configuration(LocalRunnerConfig.class);
        bind(LocalRunnerConfig.class).toInstance(localRunnerConfig);

        var agentConfigConfiguration = configuration(AgentConfigConfiguration.class);
        bind(AgentConfigConfiguration.class).toInstance(agentConfigConfiguration);

        // One clock, so a test can move the time the jobs and the read API see.
        bind(Clock.class).toInstance(Clock.systemUTC());

        // The JDK default (NativePRNG or DRBG), not getInstanceStrong(), which can block on entropy at request time.
        // One binding, so a test can supply the IVs the encryption produces.
        bind(SecureRandom.class).toInstance(new SecureRandom());
    }

    /** The Topics instruments' meter, bound once so a test can read what the app records. */
    @Provides
    @Singleton
    @Named(TopicsMetrics.METER)
    public Meter topicsMeter() {
        return GlobalOpenTelemetry.get().getMeter(TopicsMetrics.METER);
    }
}

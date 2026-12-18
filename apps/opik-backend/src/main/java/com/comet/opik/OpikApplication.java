package com.comet.opik;

import com.comet.opik.api.error.InvalidUUIDExceptionMapper;
import com.comet.opik.api.error.JsonProcessingExceptionMapper;
import com.comet.opik.api.resources.oauth.McpOAuthBundle;
import com.comet.opik.api.resources.oauth.OAuthExceptionMapper;
import com.comet.opik.api.resources.v1.events.tools.ToolsModule;
import com.comet.opik.api.resources.v1.session.RelativeLocationFilter;
import com.comet.opik.domain.template.MustacheParser;
import com.comet.opik.infrastructure.ConfigurationModule;
import com.comet.opik.infrastructure.EncryptionUtils;
import com.comet.opik.infrastructure.FilterUtils;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.WorkspaceFeaturesModule;
import com.comet.opik.infrastructure.auth.AuthModule;
import com.comet.opik.infrastructure.aws.AwsModule;
import com.comet.opik.infrastructure.bi.OpikGuiceyLifecycleEventListener;
import com.comet.opik.infrastructure.bundle.JsonUtilsConfigurationBundle;
import com.comet.opik.infrastructure.bundle.LiquibaseBundle;
import com.comet.opik.infrastructure.cache.CacheModule;
import com.comet.opik.infrastructure.db.DatabaseAnalyticsModule;
import com.comet.opik.infrastructure.db.NameGeneratorModule;
import com.comet.opik.infrastructure.events.EventListenerRegistrar;
import com.comet.opik.infrastructure.events.EventModule;
import com.comet.opik.infrastructure.http.HttpModule;
import com.comet.opik.infrastructure.job.JobGuiceyInstaller;
import com.comet.opik.infrastructure.job.JobModule;
import com.comet.opik.infrastructure.llm.LlmModule;
import com.comet.opik.infrastructure.llm.antropic.AnthropicModule;
import com.comet.opik.infrastructure.llm.customllm.CustomLlmModule;
import com.comet.opik.infrastructure.llm.freemodel.FreeModelModule;
import com.comet.opik.infrastructure.llm.gemini.GeminiModule;
import com.comet.opik.infrastructure.llm.ollama.OllamaModule;
import com.comet.opik.infrastructure.llm.openai.OpenAIModule;
import com.comet.opik.infrastructure.llm.openrouter.OpenRouterModule;
import com.comet.opik.infrastructure.llm.vertexai.VertexAIModule;
import com.comet.opik.infrastructure.otel.OtelProtobufDropwizardErrorMessageBodyWriter;
import com.comet.opik.infrastructure.otel.OtelProtobufErrorMessageBodyWriter;
import com.comet.opik.infrastructure.otel.OtelProtobufValidationErrorMessageBodyWriter;
import com.comet.opik.infrastructure.ratelimit.RateLimitModule;
import com.comet.opik.infrastructure.redaction.RedactionModule;
import com.comet.opik.infrastructure.redis.RedisModule;
import com.comet.opik.infrastructure.usagelimit.UsageLimitModule;
import com.comet.opik.infrastructure.web.InstantParamConverter;
import com.comet.opik.infrastructure.web.JsonUploadFormatMessageBodyReader;
import com.comet.opik.infrastructure.web.LocalDateParamConverter;
import com.comet.opik.utils.JsonBigDecimalDeserializer;
import com.comet.opik.utils.JsonUtils;
import com.comet.opik.utils.Offload;
import com.comet.opik.utils.OpenAiMessageJsonDeserializer;
import com.comet.opik.utils.StrictDurationDeserializer;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.module.SimpleModule;
import dev.langchain4j.model.openai.internal.chat.Message;
import io.dropwizard.configuration.EnvironmentVariableSubstitutor;
import io.dropwizard.configuration.SubstitutingSourceProvider;
import io.dropwizard.core.Application;
import io.dropwizard.core.server.AbstractServerFactory;
import io.dropwizard.core.server.DefaultServerFactory;
import io.dropwizard.core.setup.Bootstrap;
import io.dropwizard.core.setup.Environment;
import io.dropwizard.forms.MultiPartBundle;
import jakarta.servlet.DispatcherType;
import lombok.extern.slf4j.Slf4j;
import org.glassfish.jersey.server.ServerProperties;
import org.jdbi.v3.jackson2.Jackson2Plugin;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import ru.vyarus.dropwizard.guice.GuiceBundle;
import ru.vyarus.guicey.jdbi3.JdbiBundle;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;

import static com.comet.opik.infrastructure.bundle.LiquibaseBundle.DB_APP_ANALYTICS_MIGRATIONS_FILE_NAME;
import static com.comet.opik.infrastructure.bundle.LiquibaseBundle.DB_APP_ANALYTICS_NAME;
import static com.comet.opik.infrastructure.bundle.LiquibaseBundle.DB_APP_STATE_MIGRATIONS_FILE_NAME;
import static com.comet.opik.infrastructure.bundle.LiquibaseBundle.DB_APP_STATE_NAME;

@Slf4j
public class OpikApplication extends Application<OpikConfiguration> {

    public static void main(String[] args) throws Exception {
        new OpikApplication().run(args);
    }

    @Override
    public String getName() {
        return "Opik";
    }

    /**
     * Fills {@code ${VAR:-default}} in the config from the environment. Substitution in variables lets a default be
     * another variable, {@code ${NEW_NAME:-${OLD_NAME:-}}}, so a renamed variable can fall back to its old name.
     */
    public static EnvironmentVariableSubstitutor newSubstitutor() {
        return new EnvironmentVariableSubstitutor(false, true);
    }

    @Override
    public void initialize(Bootstrap<OpikConfiguration> bootstrap) {
        var substitutor = newSubstitutor();
        var provider = new SubstitutingSourceProvider(bootstrap.getConfigurationSourceProvider(), substitutor);
        bootstrap.setConfigurationSourceProvider(provider);
        bootstrap.addBundle(new MultiPartBundle());
        bootstrap.addBundle(LiquibaseBundle.builder()
                .name(DB_APP_STATE_NAME)
                .migrationsFileName(DB_APP_STATE_MIGRATIONS_FILE_NAME)
                .dataSourceFactoryFunction(conf -> FilterUtils.filterProperties(conf.getDatabase()))
                .build());
        bootstrap.addBundle(LiquibaseBundle.builder()
                .name(DB_APP_ANALYTICS_NAME)
                .migrationsFileName(DB_APP_ANALYTICS_MIGRATIONS_FILE_NAME)
                .dataSourceFactoryFunction(OpikConfiguration::getDatabaseAnalyticsMigrations)
                .build());
        // MUST be registered before the GuiceBundle below: the Redisson codecs capture JsonUtils'
        // mapper while the Guice injector is built, and configure() replaces that mapper rather than
        // mutating it. See JsonUtilsConfigurationBundle for the full reasoning.
        bootstrap.addBundle(new JsonUtilsConfigurationBundle());
        bootstrap.addBundle(GuiceBundle.builder()
                .bundles(JdbiBundle
                        .<OpikConfiguration>forDatabase(
                                (conf, env) -> FilterUtils.filterProperties(conf.getDatabase()))
                        .withPlugins(new SqlObjectPlugin(), new Jackson2Plugin()),
                        new McpOAuthBundle())
                .modules(new DatabaseAnalyticsModule(), new AuthModule(), new RedisModule(),
                        new RateLimitModule(), new NameGeneratorModule(), new HttpModule(), new EventModule(),
                        new ConfigurationModule(), new CacheModule(), new JobModule(), new AnthropicModule(),
                        new GeminiModule(), new OpenAIModule(), new OpenRouterModule(), new LlmModule(),
                        new AwsModule(), new UsageLimitModule(), new VertexAIModule(), new CustomLlmModule(),
                        new OllamaModule(), new FreeModelModule(), new ToolsModule(), new WorkspaceFeaturesModule())
                .installers(JobGuiceyInstaller.class)
                .listen(new OpikGuiceyLifecycleEventListener(), new EventListenerRegistrar())
                .enableAutoConfig()
                .build());
    }

    @Override
    public void run(OpikConfiguration configuration, Environment environment) {
        EncryptionUtils.setConfig(configuration);
        MustacheParser.setConfig(configuration.getTemplates());
        configureOffload(configuration);
        disableAdminServerUnlessEnabled(configuration);

        // Resources
        var jersey = environment.jersey();

        // Configure ObjectMapper with standard settings
        environment.getObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL);
        // Naming strategy, this is the default for all objects serving as a fallback.
        // However, it does not apply to OpenAPI documentation.
        environment.getObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SnakeCaseStrategy.INSTANCE);
        environment.getObjectMapper().configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false);
        environment.getObjectMapper().configure(SerializationFeature.WRITE_DURATIONS_AS_TIMESTAMPS, false);
        environment.getObjectMapper().enable(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS.mappedFeature());
        environment.getObjectMapper()
                .registerModule(new SimpleModule()
                        .addDeserializer(BigDecimal.class, JsonBigDecimalDeserializer.INSTANCE)
                        .addDeserializer(Message.class, OpenAiMessageJsonDeserializer.INSTANCE)
                        .addDeserializer(Duration.class, StrictDurationDeserializer.INSTANCE));

        // Read-time redaction, registered only when switched on: with the flag off there is no serializer in
        // the chain at all, so responses are written exactly as before.
        if (configuration.getRedaction().isEnabled()) {
            environment.getObjectMapper().registerModule(new RedactionModule());
        }

        int maxStringLength = configuration.getJacksonConfig().getMaxStringLength();
        long maxDocumentLength = configuration.getJacksonConfig().getMaxDocumentLength();

        // Apply the same stream-read limits to the HTTP (Dropwizard) mapper, so an oversized batch aborts
        // mid-parse before a huge node tree is built. JsonUtils itself is configured earlier, from the
        // bundle registered in initialize() — it has to happen before the Guice injector captures it.
        JsonUtils.applyStreamReadConstraints(environment.getObjectMapper(), maxStringLength, maxDocumentLength);

        jersey.property(ServerProperties.RESPONSE_SET_STATUS_OVER_SEND_ERROR, true);

        environment.servlets()
                .addFilter(RelativeLocationFilter.class.getSimpleName(), new RelativeLocationFilter())
                .addMappingForUrlPatterns(EnumSet.of(DispatcherType.REQUEST), true, RelativeLocationFilter.URL_PATTERN);

        jersey.register(JsonProcessingExceptionMapper.class);
        jersey.register(OAuthExceptionMapper.class);
        jersey.register(InvalidUUIDExceptionMapper.class);
        jersey.register(InstantParamConverter.class);
        jersey.register(LocalDateParamConverter.class);
        jersey.register(JsonUploadFormatMessageBodyReader.class);
        jersey.register(OtelProtobufErrorMessageBodyWriter.class);
        jersey.register(OtelProtobufDropwizardErrorMessageBodyWriter.class);
        jersey.register(OtelProtobufValidationErrorMessageBodyWriter.class);
    }

    /**
     * Before the server starts, so the configured request scheduler is the only one started. Its cap follows Jetty's
     * {@code server.maxThreads}: every resource chain starts on it while its Jetty thread waits.
     */
    private static void configureOffload(OpikConfiguration configuration) {
        if (!(configuration.getServerFactory() instanceof AbstractServerFactory serverFactory)) {
            throw new IllegalStateException(
                    "The request scheduler needs a server factory with a thread pool, factory '%s'"
                            .formatted(configuration.getServerFactory().getClass().getSimpleName()));
        }
        var offload = configuration.getOffload();
        Offload.configure(offload.threadCap(serverFactory.getMaxThreads()), offload.virtualThreadsQueueSize());
    }

    /**
     * Without admin connectors, nothing listens on the admin port. Runs before Dropwizard builds the server from the
     * server factory, which it does once run returns.
     */
    private static void disableAdminServerUnlessEnabled(OpikConfiguration configuration) {
        if (configuration.getAdminServer().getEnabled()) {
            return;
        }
        if (!(configuration.getServerFactory() instanceof DefaultServerFactory serverFactory)) {
            throw new IllegalStateException("adminServer.enabled false needs the default server factory, factory '%s'"
                    .formatted(configuration.getServerFactory().getClass().getSimpleName()));
        }
        serverFactory.setAdminConnectors(List.of());
        log.info("Admin server disabled: no admin connector is started");
    }
}

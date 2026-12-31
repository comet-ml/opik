package com.comet.opik.infrastructure;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.dropwizard.client.JerseyClientConfiguration;
import io.dropwizard.core.server.AbstractServerFactory;
import io.dropwizard.db.DataSourceFactory;
import io.dropwizard.jobs.JobConfiguration;
import io.dropwizard.util.Duration;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import org.apache.commons.lang3.StringUtils;

import java.util.stream.Stream;

@Getter
@Setter
public class OpikConfiguration extends JobConfiguration {

    @Valid @NotNull @JsonProperty
    private DataSourceFactory database = new DataSourceFactory();

    @Valid @NotNull @JsonProperty
    private DataSourceFactory databaseAnalyticsMigrations = new DataSourceFactory();

    @Valid @NotNull @JsonProperty
    private DatabaseAnalyticsFactory databaseAnalytics = new DatabaseAnalyticsFactory();

    @Valid @NotNull @JsonProperty
    private DatabaseAnalyticsDataModelConfig databaseAnalyticsDataModel = DatabaseAnalyticsDataModelConfig.builder()
            .build();

    @Valid @NotNull @JsonProperty
    private DatabaseAnalyticsReadOnlyFreeFormSqlConfig databaseAnalyticsReadOnlyFreeFormSql = new DatabaseAnalyticsReadOnlyFreeFormSqlConfig();

    @Valid @NotNull @JsonProperty
    private DatabaseAnalyticsReadOnlyFreeFormSqlConfig databaseAnalyticsReadOnlyFreeFormExtendedSql = new DatabaseAnalyticsReadOnlyFreeFormSqlConfig();

    @Valid @NotNull @JsonProperty
    private DatabaseAnalyticsReadOnlyFreeFormSqlConfig databaseAnalyticsReadOnlyCostIntelligenceSql = new DatabaseAnalyticsReadOnlyFreeFormSqlConfig();

    @Valid @NotNull @JsonProperty
    private CostIntelligenceSkillsConfig costIntelligenceSkills = CostIntelligenceSkillsConfig.builder().build();

    @Valid @NotNull @JsonProperty
    private CustomChartsConfig customCharts = new CustomChartsConfig();

    @Valid @NotNull @JsonProperty
    private JudgeAlignmentConfig judgeAlignment = new JudgeAlignmentConfig();

    @Valid @NotNull @JsonProperty
    private FreeFormSqlPostRunCheckConfig freeFormSqlPostRunCheck = new FreeFormSqlPostRunCheckConfig();

    @Valid @NotNull @JsonProperty
    private UuidValidationConfig uuidValidation = UuidValidationConfig.builder().build();

    @Valid @NotNull @JsonProperty
    private AuthenticationConfig authentication = new AuthenticationConfig();

    @Valid @NotNull @JsonProperty
    private SharedHttpClientHealthCheckConfig sharedHttpClientHealthCheck = new SharedHttpClientHealthCheckConfig();

    @Valid @NotNull @JsonProperty
    private ModelPricesConfig modelPrices = new ModelPricesConfig();

    @Valid @NotNull @JsonProperty
    private McpOAuthConfig mcpOAuth = new McpOAuthConfig();

    @Valid @NotNull @JsonProperty
    private CipxTokenValidationConfig cipxTokenValidation = new CipxTokenValidationConfig();

    @Valid @NotNull @JsonProperty
    private RedisConfig redis = new RedisConfig();

    @Valid @NotNull @JsonProperty
    private DistributedLockConfig distributedLock = new DistributedLockConfig();

    @Valid @NotNull @JsonProperty
    private RateLimitConfig rateLimit = new RateLimitConfig();

    @Valid @NotNull @JsonProperty
    private UsageLimitConfig usageLimit = new UsageLimitConfig();

    @Valid @NotNull @JsonProperty
    private MetadataConfig metadata = new MetadataConfig();

    @Valid @NotNull @JsonProperty
    private UsageReportConfig usageReport = new UsageReportConfig();

    @Valid @NotNull @JsonProperty
    private AnalyticsConfig analytics = new AnalyticsConfig();

    @Valid @NotNull @JsonProperty
    private CorsConfig cors = new CorsConfig();

    @Valid @NotNull @JsonProperty
    private BatchOperationsConfig batchOperations = new BatchOperationsConfig();

    @Valid @NotNull @JsonProperty
    @ToString.Exclude
    private EncryptionConfig encryption = new EncryptionConfig();

    @Valid @NotNull @JsonProperty
    @ToString.Exclude
    private OptimizerJobCredentialConfig optimizerJobCredential = OptimizerJobCredentialConfig.builder().key("")
            .build();

    @Valid @NotNull @JsonProperty
    private LlmProviderClientConfig llmProviderClient = new LlmProviderClientConfig();

    @Valid @NotNull @JsonProperty
    private LlmProviderTokenAuthConfig llmProviderTokenAuth = new LlmProviderTokenAuthConfig();

    @Valid @NotNull @JsonProperty
    private CacheConfiguration cacheManager = new CacheConfiguration();

    @Valid @NotNull @JsonProperty
    private TemplateConfig templates = TemplateConfig.builder().build();

    @Valid @NotNull @JsonProperty
    private OnlineScoringConfig onlineScoring = new OnlineScoringConfig();

    @Valid @NotNull @JsonProperty
    private DatasetExportConfig datasetExport = new DatasetExportConfig();

    @Valid @NotNull @JsonProperty
    private AgentInsightsReportConfig agentInsightsReport = new AgentInsightsReportConfig();

    @Valid @NotNull @JsonProperty
    private AnnotationQueueRoutingConfig annotationQueueRouting = new AnnotationQueueRoutingConfig();

    @Valid @NotNull @JsonProperty
    private ClickHouseLogAppenderConfig clickHouseLogAppender = new ClickHouseLogAppenderConfig();

    @Valid @NotNull @JsonProperty
    private OpenTelemetryConfig openTelemetry = new OpenTelemetryConfig();

    @Valid @NotNull @JsonProperty
    private OtlpGrpcConfig otlpGrpc = new OtlpGrpcConfig();

    @Valid @NotNull @JsonProperty
    private WorkspaceSettings workspaceSettings = WorkspaceSettings.builder().build();

    @Valid @NotNull @JsonProperty
    private S3Config s3Config = new S3Config();

    @Valid @NotNull @JsonProperty
    private GuardrailsConfig guardrails = new GuardrailsConfig();

    @Valid @NotNull @JsonProperty
    private GuardrailsTrainingDatasetConfig guardrailsTrainingDataset = new GuardrailsTrainingDatasetConfig();

    @Valid @NotNull @JsonProperty
    private GuardrailsTrainingConfig guardrailsTraining = GuardrailsTrainingConfig.builder().build();

    @Valid @NotNull @JsonProperty
    private PythonEvaluatorConfig pythonEvaluator = new PythonEvaluatorConfig();

    @Valid @NotNull @JsonProperty
    private JerseyClientConfiguration jerseyClient = new JerseyClientConfiguration();

    @Valid @NotNull @JsonProperty
    private ServiceTogglesConfig serviceToggles = new ServiceTogglesConfig();

    @Valid @NotNull @JsonProperty
    private TraceThreadConfig traceThreadConfig = new TraceThreadConfig();

    @Valid @NotNull @JsonProperty
    private JobTimeoutConfig jobTimeout = new JobTimeoutConfig();

    @Valid @NotNull @JsonProperty
    private ResponseFormattingConfig responseFormatting = new ResponseFormattingConfig();

    @Valid @NotNull @JsonProperty
    private WebhookConfig webhook = new WebhookConfig();

    @Valid @NotNull @JsonProperty
    private AlertsEventBridgeConfig alertsEventBridge = new AlertsEventBridgeConfig();

    @Valid @JsonProperty
    private QueuesConfig queues = new QueuesConfig();

    @Valid @NotNull @JsonProperty
    private JacksonConfig jacksonConfig = new JacksonConfig();

    @Valid @NotNull @JsonProperty
    private OffloadConfig offload = OffloadConfig.builder().build();

    @Valid @NotNull @JsonProperty
    private AttachmentsConfig attachmentsConfig = new AttachmentsConfig();

    @Valid @NotNull @JsonProperty
    private FreeModelConfig freeModel = new FreeModelConfig();

    @Valid @NotNull @JsonProperty
    private OptimizationLogsConfig optimizationLogs = new OptimizationLogsConfig();

    @Valid @NotNull @JsonProperty
    private OptimizationStalledReaperConfig optimizationStalledReaper = OptimizationStalledReaperConfig.builder()
            .build();

    @Valid @NotNull @JsonProperty
    private RetentionConfig retention = new RetentionConfig();

    @Valid @NotNull @JsonProperty
    private PartitionMetricsConfig partitionMetrics = new PartitionMetricsConfig();

    @Valid @NotNull @JsonProperty
    private SpanWeeksBackfillConfig spanWeeksBackfill = SpanWeeksBackfillConfig.builder().build();

    @Valid @NotNull @JsonProperty
    private DatasetVersioningMigrationConfig datasetVersioningMigration = new DatasetVersioningMigrationConfig();

    @Valid @NotNull @JsonProperty
    private DatasetVersioningConfig datasetVersioning = DatasetVersioningConfig.builder().build();

    @Valid @NotNull @JsonProperty
    private LocalRunnerConfig localRunner = new LocalRunnerConfig();

    @Valid @NotNull @JsonProperty
    private StreamConsumerReaperConfig streamConsumerReaper = StreamConsumerReaperConfig.builder().build();

    @Valid @NotNull @JsonProperty
    private ExperimentAggregatesConfig experimentAggregates = new ExperimentAggregatesConfig();

    @Valid @NotNull @JsonProperty
    private ExperimentDenormalizationConfig experimentDenormalization = new ExperimentDenormalizationConfig();

    @Valid @NotNull @JsonProperty
    private ProjectLastUpdatedFlushConfig projectLastUpdatedFlush = new ProjectLastUpdatedFlushConfig();

    @Valid @NotNull @JsonProperty
    private LlmModelRegistryConfig llmModelRegistry = new LlmModelRegistryConfig();

    @Valid @NotNull @JsonProperty
    private OllieStateConfig ollieStateConfig = new OllieStateConfig();

    @Valid @NotNull @JsonProperty
    private TestSuiteConfig testSuite = new TestSuiteConfig();

    @Valid @NotNull @JsonProperty
    private ExperimentExecutionConfig experimentExecution = new ExperimentExecutionConfig();

    @Valid @NotNull @JsonProperty
    private AgentConfigConfiguration agentConfig = new AgentConfigConfiguration();

    @Valid @NotNull @JsonProperty
    private EnvironmentConfig environment = EnvironmentConfig.builder().build();

    @Valid @NotNull @JsonProperty
    private EvaluationStartersConfig evaluationStarters = EvaluationStartersConfig.builder().build();

    @Valid @NotNull @JsonProperty
    private ReportGenerationConfig reportGeneration = new ReportGenerationConfig();

    @Valid @NotNull @JsonProperty
    private RedactionConfig redaction = new RedactionConfig();

    @Valid @NotNull @JsonProperty
    private AiLabelsConfig aiLabels = new AiLabelsConfig();

    @Valid @NotNull @JsonProperty
    private InferenceConfig inference = new InferenceConfig();

    @Valid @NotNull @JsonProperty
    private TopicsConfig topics = new TopicsConfig();

    @Valid @NotNull @JsonProperty
    private WorkspaceFeaturesConfig workspaceFeatures = new WorkspaceFeaturesConfig();

    // The request scheduler stands in for the Jetty thread a request waits on, so it must never throttle requests.
    @JsonIgnore
    @AssertTrue(message = "offload.virtualThreadsCap (OFFLOAD_VIRTUAL_THREADS_CAP) must not be below server.maxThreads: requests would queue behind the request scheduler")
    public boolean isOffloadCapAtLeastServerMaxThreads() {
        if (offload == null || !(getServerFactory() instanceof AbstractServerFactory serverFactory)) {
            return true;
        }
        return offload.threadCap(serverFactory.getMaxThreads()) >= serverFactory.getMaxThreads();
    }

    @JsonIgnore
    @AssertTrue(message = "inference.url (OPIK_INFERENCE_URL) and inference.credential (OPIK_INFERENCE_CREDENTIAL) or inference.tokenFile (OPIK_INFERENCE_TOKEN_FILE) must be set when serviceToggles.guardrailsValidationsEnabled (TOGGLE_GUARDRAILS_VALIDATIONS_ENABLED) is true: the backend runs guardrail checks on opik-inference")
    public boolean isGuardrailsInferenceConfigured() {
        return !serviceToggles.isGuardrailsValidationsEnabled() || inference.isConfigured();
    }

    // Every guardrail models endpoint passes the guardrails gate, which needs the validations toggle: fine-tuning alone
    // would only make each of them a 403.
    @JsonIgnore
    @AssertTrue(message = "serviceToggles.guardrailsFineTuningEnabled (TOGGLE_GUARDRAILS_FINE_TUNING_ENABLED) requires serviceToggles.guardrailsValidationsEnabled (TOGGLE_GUARDRAILS_VALIDATIONS_ENABLED): guardrail models are used by guardrail checks")
    public boolean isGuardrailsValidationsEnabledForFineTuning() {
        return !serviceToggles.isGuardrailsFineTuningEnabled() || serviceToggles.isGuardrailsValidationsEnabled();
    }

    @JsonIgnore
    @AssertTrue(message = "inference.url (OPIK_INFERENCE_URL) and inference.credential (OPIK_INFERENCE_CREDENTIAL) or inference.tokenFile (OPIK_INFERENCE_TOKEN_FILE) must be set when aiLabels.enabled (AI_LABELS_ENABLED) is true")
    public boolean isAiLabelsInferenceConfigured() {
        return !aiLabels.isEnabled() || inference.isConfigured();
    }

    @Valid @NotNull @JsonProperty
    private AdminServerConfig adminServer;

    @JsonIgnore
    @AssertTrue(message = "alertsEventBridge.eventBus (ALERTS_EVENTBRIDGE_EVENT_BUS) must be set when serviceToggles.eventBridgeAlertsEnabled (ALERTS_EVENTBRIDGE_ENABLED) is true")
    public boolean isAlertsEventBridgeBusConfigured() {
        return !serviceToggles.isEventBridgeAlertsEnabled() || StringUtils.isNotBlank(alertsEventBridge.getEventBus());
    }

    // ai-labels reads traces only in their post-cutover layout; spans it reads in either (it runs before that cutover).
    @JsonIgnore
    @AssertTrue(message = "aiLabels.enabled (AI_LABELS_ENABLED) requires databaseAnalyticsDataModel.traceColumnsNonNullable (ANALYTICS_DB_DATA_MODEL_TRACE_COLUMNS_NON_NULLABLE): ai-labels reads only the cut-over traces table")
    public boolean isAiLabelsDataModelSupported() {
        return !aiLabels.isEnabled() || databaseAnalyticsDataModel.traceColumnsNonNullable();
    }

    // Topics embeds ai-labels' summaries through ai-labels' opik-inference deployment: without labels there is nothing.
    @JsonIgnore
    @AssertTrue(message = "topics.enabled (TOPICS_ENABLED) requires aiLabels.enabled (AI_LABELS_ENABLED), inference.url (OPIK_INFERENCE_URL) and inference.credential (OPIK_INFERENCE_CREDENTIAL) or inference.tokenFile (OPIK_INFERENCE_TOKEN_FILE)")
    public boolean isTopicsAiLabelsEnabled() {
        return !topics.isEnabled() || (aiLabels.isEnabled() && inference.isConfigured());
    }

    @JsonIgnore
    @AssertTrue(message = "inference.maxConcurrentDecides (OPIK_INFERENCE_MAX_CONCURRENT_DECIDES) + aiLabels.loadConcurrency (AI_LABELS_LOAD_CONCURRENCY, when ai-labels is on) + topics.vectors.embedConcurrency (TOPICS_VECTORS_EMBED_CONCURRENCY) + inference.maxConcurrentGenerates (OPIK_INFERENCE_MAX_CONCURRENT_GENERATES), the last two when Topics is on, must be below jerseyClient.maxConnectionsPerRoute (JERSEY_CLIENT_MAX_CONNECTIONS_PER_ROUTE) when serviceToggles.guardrailsValidationsEnabled (TOGGLE_GUARDRAILS_VALIDATIONS_ENABLED) is true: guardrail decide calls share that pool with the other calls to opik-inference")
    public boolean isInferenceCallsWithinConnectionPool() {
        if (!serviceToggles.isGuardrailsValidationsEnabled() || inference == null || jerseyClient == null) {
            return true;
        }
        // Only the features that are on call opik-inference. Summed as long so a value near Integer.MAX_VALUE can't
        // overflow past the check.
        long loadConcurrency = aiLabels.isEnabled() ? aiLabels.getLoadConcurrency() : 0;
        long embedConcurrency = topics.isEnabled() && topics.getVectors() != null
                ? topics.getVectors().getEmbedConcurrency()
                : 0;
        long generateConcurrency = topics.isEnabled() ? inference.getMaxConcurrentGenerates() : 0;
        return inference.getMaxConcurrentDecides() + loadConcurrency + embedConcurrency
                + generateConcurrency < jerseyClient.getMaxConnectionsPerRoute();
    }

    @JsonIgnore
    @AssertTrue(message = "topics.vectors.embedBatchSize must not be above inference.limits.maxEmbedInputs") public boolean isTopicsEmbedBatchWithinLimits() {
        return topics.getVectors() == null || inference.getLimits() == null
                || topics.getVectors().getEmbedBatchSize() <= inference.getLimits().getMaxEmbedInputs();
    }

    @JsonIgnore
    @AssertTrue(message = "topics.vectors.embedTimeout must not be above inference.limits.maxEmbedDeadline") public boolean isTopicsEmbedTimeoutWithinLimits() {
        var vectors = topics.getVectors();
        var limits = inference.getLimits();
        return vectors == null || limits == null || notAbove(vectors.getEmbedTimeout(), limits.getMaxEmbedDeadline());
    }

    @JsonIgnore
    @AssertTrue(message = "inference.realtime.decideDeadline must not be above inference.limits.maxDecideRealtimeDeadline") public boolean isDecideDeadlineWithinLimits() {
        var realtime = inference.getRealtime();
        var limits = inference.getLimits();
        return realtime == null || limits == null
                || notAbove(realtime.getDecideDeadline(), limits.getMaxDecideRealtimeDeadline());
    }

    /** A bound left unset is checked by its own field's validation, not here. */
    private static boolean notAbove(Duration value, Duration limit) {
        return value == null || limit == null || value.toMilliseconds() <= limit.toMilliseconds();
    }

    @JsonIgnore
    @AssertTrue(message = "topics.run.llmDeadline, namingDeadline and verifyDeadline must not be above inference.limits.maxGenerateBatchDeadline") public boolean isTopicsLlmDeadlinesWithinLimits() {
        var run = topics.getRun();
        var limits = inference.getLimits();
        return run == null || limits == null
                || Stream.of(run.getLlmDeadline(), run.getNamingDeadline(), run.getVerifyDeadline())
                        .allMatch(deadline -> notAbove(deadline, limits.getMaxGenerateBatchDeadline()));
    }
}

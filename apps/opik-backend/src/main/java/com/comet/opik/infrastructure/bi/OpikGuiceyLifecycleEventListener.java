package com.comet.opik.infrastructure.bi;

import com.comet.opik.api.resources.v1.jobs.AgentInsightsAutoFirstRunJob;
import com.comet.opik.api.resources.v1.jobs.AgentInsightsReportJob;
import com.comet.opik.api.resources.v1.jobs.AiLabelsJob;
import com.comet.opik.api.resources.v1.jobs.AlertJob;
import com.comet.opik.api.resources.v1.jobs.AnnotationQueueRoutingFlushJob;
import com.comet.opik.api.resources.v1.jobs.ClickHousePartitionMetricsJob;
import com.comet.opik.api.resources.v1.jobs.DatasetVersionItemsTotalMigrationJob;
import com.comet.opik.api.resources.v1.jobs.ExperimentDenormalizationJob;
import com.comet.opik.api.resources.v1.jobs.GuardrailTrainingRunsJob;
import com.comet.opik.api.resources.v1.jobs.LocalRunnerReaperJob;
import com.comet.opik.api.resources.v1.jobs.MetricsAlertJob;
import com.comet.opik.api.resources.v1.jobs.OptimizationStalledReaperJob;
import com.comet.opik.api.resources.v1.jobs.ProjectLastUpdatedFlushJob;
import com.comet.opik.api.resources.v1.jobs.RetentionCatchUpJob;
import com.comet.opik.api.resources.v1.jobs.RetentionEstimationJob;
import com.comet.opik.api.resources.v1.jobs.RetentionSlidingWindowJob;
import com.comet.opik.api.resources.v1.jobs.SpanWeeksBackfillJob;
import com.comet.opik.api.resources.v1.jobs.StreamConsumerReaperJob;
import com.comet.opik.api.resources.v1.jobs.TopicVectorsJob;
import com.comet.opik.api.resources.v1.jobs.TopicsDiscoveryJob;
import com.comet.opik.api.resources.v1.jobs.TopicsSweepJob;
import com.comet.opik.api.resources.v1.jobs.TraceThreadsClosingJob;
import com.comet.opik.domain.ailabels.AiLabelWorkspaceService;
import com.comet.opik.infrastructure.AnnotationQueueRoutingConfig;
import com.comet.opik.infrastructure.ExperimentDenormalizationConfig;
import com.comet.opik.infrastructure.LlmModelRegistryConfig;
import com.comet.opik.infrastructure.LocalRunnerConfig;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.OptimizationStalledReaperConfig;
import com.comet.opik.infrastructure.PartitionMetricsConfig;
import com.comet.opik.infrastructure.ProjectLastUpdatedFlushConfig;
import com.comet.opik.infrastructure.RetentionConfig;
import com.comet.opik.infrastructure.StreamConsumerReaperConfig;
import com.comet.opik.infrastructure.TraceThreadConfig;
import com.comet.opik.infrastructure.llm.LlmModelRegistryRefreshJob;
import com.google.inject.Injector;
import io.dropwizard.jobs.GuiceJobManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.quartz.CronScheduleBuilder;
import org.quartz.InterruptableJob;
import org.quartz.JobBuilder;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.TriggerBuilder;
import org.quartz.impl.matchers.GroupMatcher;
import ru.vyarus.dropwizard.guice.module.lifecycle.GuiceyLifecycle;
import ru.vyarus.dropwizard.guice.module.lifecycle.GuiceyLifecycleListener;
import ru.vyarus.dropwizard.guice.module.lifecycle.event.GuiceyLifecycleEvent;
import ru.vyarus.dropwizard.guice.module.lifecycle.event.InjectorPhaseEvent;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

@Slf4j
@RequiredArgsConstructor
public class OpikGuiceyLifecycleEventListener implements GuiceyLifecycleListener {

    // This event cannot depend on authentication
    private final AtomicReference<Injector> injector = new AtomicReference<>();

    private final AtomicReference<GuiceJobManager> guiceJobManager = new AtomicReference<>();

    @Override
    public void onEvent(GuiceyLifecycleEvent event) {

        switch (event.getType()) {
            case GuiceyLifecycle.ApplicationRun -> installJobScheduler(event);
            case GuiceyLifecycle.ApplicationStarted -> {
                reportInstallationsIfNeeded();
                setupDailyJob();
                setTraceThreadsClosingJob();
                setAlertJob();
                setMetricsAlertJob();
                setAgentInsightsJobs();
                setExperimentDenormalizationJob();
                setProjectLastUpdatedFlushJob();
                setAnnotationQueueRoutingFlushJob();
                setAiLabelsJob();
                setTopicVectorsJob();
                setTopicsDiscoveryJob();
                setTopicsSweepJob();
                setLocalRunnerReaperJob();
                setStreamConsumerReaperJob();
                setOptimizationStalledReaperJob();
                setGuardrailTrainingRunsJob();
                setRetentionJobs();
                setPartitionMetricsJob();
                setSpanWeeksBackfillJob();
                setLlmModelRegistryRefreshJob();
                scheduleDatasetVersionItemsTotalMigrationJobIfEnabled();
            }

            case GuiceyLifecycle.ApplicationShutdown -> shutdownJobManagerScheduler();
        }
    }

    private void reportInstallationsIfNeeded() {
        var installationReportService = injector.get().getInstance(InstallationReportService.class);

        installationReportService.reportInstallation();
    }

    private void installJobScheduler(GuiceyLifecycleEvent event) {
        if (event instanceof InjectorPhaseEvent injectorEvent) {
            injector.set(injectorEvent.getInjector());

            log.info("Installing jobs...");
            guiceJobManager.set(injector.get().getInstance(GuiceJobManager.class));
            log.info("Jobs installed.");
        }
    }

    private void setupDailyJob() {

        var usageReportConfig = injector.get().getInstance(OpikConfiguration.class).getUsageReport();

        if (!usageReportConfig.isEnabled()) {
            disableJob();
        } else {
            runReportIfNeeded();
        }
    }

    private void setTraceThreadsClosingJob() {
        TraceThreadConfig traceThreadConfig = injector.get().getInstance(OpikConfiguration.class)
                .getTraceThreadConfig();

        if (!traceThreadConfig.isEnabled()) {
            log.info("Trace thread closing job is disabled, skipping job setup");
            return;
        }

        scheduleRepeatingJob(TraceThreadsClosingJob.class,
                traceThreadConfig.getCloseTraceThreadJobInterval().toJavaDuration(), null);
    }

    private void setExperimentDenormalizationJob() {
        ExperimentDenormalizationConfig denormConfig = injector.get().getInstance(OpikConfiguration.class)
                .getExperimentDenormalization();

        if (!denormConfig.isEnabled()) {
            log.info("Experiment denormalization job is disabled, skipping job setup");
            return;
        }

        scheduleRepeatingJob(ExperimentDenormalizationJob.class,
                denormConfig.getJobInterval().toJavaDuration(), null);
    }

    private void setAlertJob() {
        var debouncingConfig = injector.get().getInstance(OpikConfiguration.class).getWebhook().getDebouncing();

        scheduleRepeatingJob(AlertJob.class, debouncingConfig.getAlertJobInterval().toJavaDuration(), null);
    }

    private void setMetricsAlertJob() {
        var webhookConfig = injector.get().getInstance(OpikConfiguration.class).getWebhook();

        if (webhookConfig == null || webhookConfig.getMetrics() == null) {
            log.warn("Webhook metrics configuration not found, skipping metrics alert job setup");
            return;
        }

        scheduleRepeatingJob(MetricsAlertJob.class,
                webhookConfig.getMetrics().getFixedDelay().toJavaDuration(),
                webhookConfig.getMetrics().getInitialDelay().toJavaDuration());
    }

    private void setProjectLastUpdatedFlushJob() {
        ProjectLastUpdatedFlushConfig flushConfig = injector.get().getInstance(OpikConfiguration.class)
                .getProjectLastUpdatedFlush();

        if (!flushConfig.isEnabled() || !flushConfig.isJobEnabled()) {
            log.info("Project last-updated flush job is disabled, skipping job setup");
            return;
        }

        scheduleRepeatingJob(ProjectLastUpdatedFlushJob.class,
                flushConfig.getJobInterval().toJavaDuration(), null);
    }

    private void setAnnotationQueueRoutingFlushJob() {
        var serviceToggles = injector.get().getInstance(OpikConfiguration.class).getServiceToggles();

        if (!serviceToggles.isAnnotationQueueAutomationEnabled()) {
            log.info("Annotation queue automation is disabled, skipping flush job setup");
            return;
        }

        AnnotationQueueRoutingConfig routingConfig = injector.get().getInstance(OpikConfiguration.class)
                .getAnnotationQueueRouting();

        scheduleRepeatingJob(AnnotationQueueRoutingFlushJob.class,
                routingConfig.getJobInterval().toJavaDuration(), null);
    }

    private void setAiLabelsJob() {
        var aiLabelsConfig = injector.get().getInstance(OpikConfiguration.class).getAiLabels();

        if (!aiLabelsConfig.isEnabled()) {
            log.info("ai-labels is disabled, skipping job setup");
            return;
        }

        injector.get().getInstance(AiLabelWorkspaceService.class).warnAboutUnlistedRows();

        scheduleRepeatingJob(AiLabelsJob.class, aiLabelsConfig.getTickInterval().toJavaDuration(), null);
    }

    private void setTopicVectorsJob() {
        var topicsConfig = injector.get().getInstance(OpikConfiguration.class).getTopics();

        if (!topicsConfig.isEnabled()) {
            log.info("Topic vectors are disabled, skipping job setup");
            return;
        }

        scheduleRepeatingJob(TopicVectorsJob.class, topicsConfig.getVectors().getTickInterval().toJavaDuration(),
                null);
    }

    private void setTopicsDiscoveryJob() {
        var topicsConfig = injector.get().getInstance(OpikConfiguration.class).getTopics();

        if (!topicsConfig.isEnabled()) {
            log.info("Topics discovery job is disabled, skipping job setup");
            return;
        }

        scheduleRepeatingJob(TopicsDiscoveryJob.class, topicsConfig.getRuns().getPlanInterval().toJavaDuration(),
                null);
    }

    private void setTopicsSweepJob() {
        var topicsConfig = injector.get().getInstance(OpikConfiguration.class).getTopics();

        if (!topicsConfig.isEnabled()) {
            log.info("Topics sweep job is disabled, skipping job setup");
            return;
        }

        scheduleRepeatingJob(TopicsSweepJob.class, topicsConfig.getStorage().getSweepInterval().toJavaDuration(),
                null);
    }

    private void setLocalRunnerReaperJob() {
        LocalRunnerConfig localRunnerConfig = injector.get().getInstance(OpikConfiguration.class).getLocalRunner();

        scheduleRepeatingJob(LocalRunnerReaperJob.class,
                localRunnerConfig.getReaperJobInterval().toJavaDuration(), null);
    }

    private void setStreamConsumerReaperJob() {
        StreamConsumerReaperConfig reaperConfig = injector.get().getInstance(OpikConfiguration.class)
                .getStreamConsumerReaper();

        if (!reaperConfig.enabled()) {
            log.info("Stream consumer reaper job is disabled, skipping job setup");
            return;
        }

        scheduleRepeatingJob(StreamConsumerReaperJob.class,
                reaperConfig.jobInterval().toJavaDuration(),
                reaperConfig.startupDelay().toJavaDuration());
    }

    private void setGuardrailTrainingRunsJob() {
        var configuration = injector.get().getInstance(OpikConfiguration.class);
        var trainingConfig = configuration.getGuardrailsTraining();

        if (!configuration.getServiceToggles().isGuardrailsFineTuningEnabled() || !trainingConfig.pollEnabled()) {
            log.info("Guardrail training runs poll is disabled, skipping job setup");
            return;
        }

        scheduleRepeatingJob(GuardrailTrainingRunsJob.class, trainingConfig.pollInterval().toJavaDuration(),
                trainingConfig.startupDelay().toJavaDuration());
    }

    private void setOptimizationStalledReaperJob() {
        OptimizationStalledReaperConfig reaperConfig = injector.get().getInstance(OpikConfiguration.class)
                .getOptimizationStalledReaper();

        if (!reaperConfig.enabled()) {
            log.info("Optimization stalled reaper job is disabled, skipping job setup");
            return;
        }

        scheduleRepeatingJob(OptimizationStalledReaperJob.class,
                reaperConfig.jobInterval().toJavaDuration(),
                reaperConfig.startupDelay().toJavaDuration());
    }

    private void setRetentionJobs() {
        RetentionConfig retentionConfig = injector.get().getInstance(OpikConfiguration.class).getRetention();

        if (!retentionConfig.isEnabled()) {
            log.info("Retention jobs are disabled, skipping job setup");
            return;
        }

        scheduleRepeatingJob(RetentionSlidingWindowJob.class, retentionConfig.getInterval(), null);

        if (retentionConfig.getCatchUp().isEnabled()) {
            scheduleRepeatingJob(RetentionEstimationJob.class,
                    Duration.ofMinutes(retentionConfig.getCatchUp().getEstimationIntervalMinutes()), null);
            scheduleRepeatingJob(RetentionCatchUpJob.class,
                    retentionConfig.getCatchUp().getCatchUpInterval(), null);
        } else {
            log.info("Retention catch-up jobs are disabled, skipping estimation and catch-up job setup");
        }
    }

    private void setPartitionMetricsJob() {
        PartitionMetricsConfig partitionMetricsConfig = injector.get().getInstance(OpikConfiguration.class)
                .getPartitionMetrics();

        if (!partitionMetricsConfig.isEnabled()) {
            log.info("ClickHouse partition metrics job is disabled, skipping job setup");
            return;
        }

        scheduleRepeatingJob(ClickHousePartitionMetricsJob.class,
                partitionMetricsConfig.getInterval().toJavaDuration(), null);
    }

    private void setSpanWeeksBackfillJob() {
        var configuration = injector.get().getInstance(OpikConfiguration.class);

        if (!configuration.getDatabaseAnalyticsDataModel().spanWeeksBackfillEnabled()) {
            log.info("Span weeks backfill job is disabled, skipping job setup");
            return;
        }

        scheduleRepeatingJob(SpanWeeksBackfillJob.class,
                configuration.getSpanWeeksBackfill().interval().toJavaDuration(), null);
    }

    private void setAgentInsightsJobs() {
        var serviceToggles = injector.get().getInstance(OpikConfiguration.class).getServiceToggles();

        // The daily sweep also enqueues the skill reviews runs, so either feature schedules it.
        if (!serviceToggles.isAgentInsightsActive() && !serviceToggles.isSkillReviewsActive()) {
            log.info("Agent Insights and skill reviews are disabled, skipping report and auto-first-run job setup");
            return;
        }

        var reportConfig = injector.get().getInstance(OpikConfiguration.class).getAgentInsightsReport();
        scheduleCronJob(AgentInsightsReportJob.class, reportConfig.getSchedule());
        if (serviceToggles.isAgentInsightsActive()) {
            scheduleCronJob(AgentInsightsAutoFirstRunJob.class, reportConfig.getAutoFirstRunSchedule());
        }
    }

    private void scheduleCronJob(Class<? extends org.quartz.Job> jobClass, String cronExpression) {
        var jobDetail = JobBuilder.newJob(jobClass)
                .storeDurably()
                .build();

        var trigger = TriggerBuilder.newTrigger()
                .forJob(jobDetail)
                .withSchedule(CronScheduleBuilder.cronSchedule(cronExpression)
                        .inTimeZone(java.util.TimeZone.getTimeZone(java.time.ZoneOffset.UTC)))
                .build();

        try {
            var scheduler = getScheduler();
            scheduler.addJob(jobDetail, false);
            scheduler.scheduleJob(trigger);
            log.info("'{}' scheduled successfully with cron '{}'", jobClass.getSimpleName(), cronExpression);
        } catch (SchedulerException e) {
            log.error("Failed to schedule '{}'", jobClass.getSimpleName(), e);
        }
    }

    private void scheduleRepeatingJob(Class<? extends org.quartz.Job> jobClass, Duration interval,
            Duration initialDelay) {
        var jobDetail = JobBuilder.newJob(jobClass)
                .storeDurably()
                .build();

        var triggerBuilder = TriggerBuilder.newTrigger()
                .forJob(jobDetail)
                .withSchedule(
                        org.quartz.SimpleScheduleBuilder.simpleSchedule()
                                .withIntervalInMilliseconds(interval.toMillis())
                                .repeatForever());

        if (initialDelay != null && !initialDelay.isZero()) {
            triggerBuilder.startAt(java.util.Date.from(java.time.Instant.now().plus(initialDelay)));
        } else {
            triggerBuilder.startNow();
        }

        try {
            var scheduler = getScheduler();
            scheduler.addJob(jobDetail, false);
            scheduler.scheduleJob(triggerBuilder.build());
            log.info("'{}' scheduled successfully with interval '{}'", jobClass.getSimpleName(), interval);
        } catch (SchedulerException e) {
            log.error("Failed to schedule '{}'", jobClass.getSimpleName(), e);
        }
    }

    private void runReportIfNeeded() {
        JobKey key = JobKey.jobKey(DailyUsageReportJob.class.getName());

        try {
            var scheduler = getScheduler();
            var trigger = TriggerBuilder.newTrigger().startNow().forJob(key).build();
            scheduler.scheduleJob(trigger);
            log.info("Daily usage report enabled, running job during startup.");
        } catch (SchedulerException e) {
            log.error("Failed to schedule job '{}'", key, e);
        }
    }

    private void disableJob() {
        log.info("Daily usage report disabled, unregistering job.");

        var scheduler = getScheduler();

        var jobKey = new JobKey(DailyUsageReportJob.class.getName());

        try {
            if (scheduler.checkExists(jobKey)) {
                var deleted = scheduler.deleteJob(jobKey);
                log.info("Job '{}' unregistered. Deleted: {}", jobKey, deleted);
            } else {
                log.info("Job '{}' not found.", jobKey);
            }
        } catch (SchedulerException e) {
            log.error("Failed to unregister job '{}'", jobKey, e);
        }
    }

    private Scheduler getScheduler() {
        return guiceJobManager.get().getScheduler();
    }

    private void shutdownJobManagerScheduler() {
        var jobManager = guiceJobManager.get();
        if (jobManager == null) {
            log.info("GuiceJobManager instance already cleared, nothing to shutdown");
            return;
        }
        interruptTopicsJobs();
        var scheduler = jobManager.getScheduler();
        try {
            log.info("Attempting to delete all jobs from the scheduler...");
            scheduler.deleteJobs(scheduler.getJobKeys(GroupMatcher.anyGroup()).stream().toList());
            log.info("Jobs deleted");
        } catch (SchedulerException exception) {
            log.warn("Error deleting jobs during scheduler shutdown", exception);
        }
        try {
            log.info("Attempting scheduler shutdown...");
            scheduler.shutdown(false); // Don't wait for jobs to complete
            log.info("Scheduler shutdown completed");
        } catch (SchedulerException exception) {
            log.warn("Error shutting down scheduler", exception);
        }
        guiceJobManager.set(null);
        log.info("Cleared GuiceJobManager instance");
    }

    /**
     * A topics job runs detached from its Quartz fire, so the scheduler's shutdown never reaches it: interrupt it here,
     * which cancels its run in flight and frees its lock. The checks match {@link #setTopicVectorsJob()},
     * {@link #setTopicsDiscoveryJob()} and {@link #setTopicsSweepJob()}, so a disabled job is never created at
     * shutdown. Each job has its own try: a failure is logged, and the next job and the rest of the shutdown still run.
     */
    private void interruptTopicsJobs() {
        if (injector.get().getInstance(OpikConfiguration.class).getTopics().isEnabled()) {
            interruptJob(TopicVectorsJob.class);
            interruptJob(TopicsDiscoveryJob.class);
            interruptJob(TopicsSweepJob.class);
        }
    }

    private void interruptJob(Class<? extends InterruptableJob> jobClass) {
        try {
            injector.get().getInstance(jobClass).interrupt();
        } catch (Exception exception) {
            log.warn("Error interrupting {} during scheduler shutdown", jobClass.getSimpleName(), exception);
        }
    }

    private void setLlmModelRegistryRefreshJob() {
        LlmModelRegistryConfig registryConfig = injector.get().getInstance(OpikConfiguration.class)
                .getLlmModelRegistry();

        if (!registryConfig.isRemoteEnabled()) {
            log.info("LLM model registry remote refresh is disabled, skipping job setup");
            return;
        }

        scheduleRepeatingJob(LlmModelRegistryRefreshJob.class,
                Duration.ofSeconds(registryConfig.getRefreshIntervalSeconds()), null);
    }

    /**
     * Schedules the dataset version items_total migration job if enabled.
     * <p>
     * This is a one-time migration job that runs after application startup with a configurable delay.
     * The job calculates and updates the items_total field for dataset versions created by
     * Liquibase migrations. After successful completion, disable the job by setting
     * {@code datasetVersioningMigration.itemsTotalEnabled: false} in the configuration.
     */
    private void scheduleDatasetVersionItemsTotalMigrationJobIfEnabled() {
        var config = injector.get().getInstance(OpikConfiguration.class).getDatasetVersioningMigration();

        if (config == null || !config.isItemsTotalEnabled()) {
            log.info("Dataset version items_total migration job is disabled");
            return;
        }

        try {
            Duration startupDelay = Duration.ofSeconds(config.getItemsTotalStartupDelaySeconds());

            var jobDetail = JobBuilder.newJob(DatasetVersionItemsTotalMigrationJob.class)
                    .storeDurably()
                    .build();

            // Schedule job to run once after startup delay
            var trigger = TriggerBuilder.newTrigger()
                    .forJob(jobDetail)
                    .startAt(java.util.Date.from(java.time.Instant.now().plus(startupDelay)))
                    .build();

            var scheduler = getScheduler();
            scheduler.addJob(jobDetail, false);
            scheduler.scheduleJob(trigger);

            log.info("Dataset version items_total migration job scheduled successfully with startup delay of '{}'",
                    startupDelay);
            log.info("The job will run once. After successful completion, disable it by setting " +
                    "datasetVersioningMigration.itemsTotalEnabled: false");
        } catch (SchedulerException e) {
            log.error("Failed to schedule dataset version items_total migration job", e);
        } catch (Exception e) {
            log.error("Unexpected error setting up dataset version items_total migration job", e);
        }
    }

}

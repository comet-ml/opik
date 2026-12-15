package com.comet.opik.infrastructure;

import com.comet.opik.infrastructure.queues.Queue;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.dropwizard.jackson.Jackson;
import io.dropwizard.jersey.validation.Validators;
import io.dropwizard.util.Duration;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class QueuesConfigTest {

    private static final String OPTIMIZER_QUEUE = Queue.OPTIMIZER_CLOUD.toString();

    @Test
    void queueEntryWithOnlyJobTtlValidatesAndFallsBackToDefaults() throws Exception {
        var config = bind("""
                enabled: true
                defaultJobTtl: 14 days
                defaultResultTtl: 7 minutes
                defaultFailureTtl: 3 hours
                defaultJobTimeout: 95 minutes
                queues:
                  "%s":
                    jobTTl: 2 hours
                """.formatted(OPTIMIZER_QUEUE));

        assertThat(Validators.newValidator().validate(config)).isEmpty();
        var queue = config.getQueueOrDefault(OPTIMIZER_QUEUE);
        assertThat(queue.getJobTTl()).isEqualTo(Duration.hours(2));
        assertThat(queue.getResultTtl()).isEqualTo(Duration.minutes(7));
        assertThat(queue.getFailureTtl()).isEqualTo(Duration.hours(3));
        assertThat(queue.getJobTimeout()).isEqualTo(Duration.minutes(95));
    }

    @Test
    void queueEntryValuesWinOverDefaults() throws Exception {
        var config = bind("""
                enabled: true
                defaultJobTtl: 14 days
                defaultResultTtl: 7 minutes
                defaultFailureTtl: 3 hours
                defaultJobTimeout: 95 minutes
                queues:
                  "%s":
                    jobTTl: 2 hours
                    resultTtl: 1 minute
                    failureTtl: 30 minutes
                    jobTimeout: 400 minutes
                """.formatted(OPTIMIZER_QUEUE));

        var queue = config.getQueueOrDefault(OPTIMIZER_QUEUE);
        assertThat(queue.getResultTtl()).isEqualTo(Duration.minutes(1));
        assertThat(queue.getFailureTtl()).isEqualTo(Duration.minutes(30));
        assertThat(queue.getJobTimeout()).isEqualTo(Duration.minutes(400));
    }

    @Test
    void unconfiguredQueueUsesDefaults() throws Exception {
        var config = bind("""
                enabled: true
                defaultJobTtl: 14 days
                defaultResultTtl: 7 minutes
                defaultFailureTtl: 3 hours
                defaultJobTimeout: 95 minutes
                """);

        var queue = config.getQueueOrDefault(OPTIMIZER_QUEUE);
        assertThat(queue.getJobTTl()).isEqualTo(Duration.days(14));
        assertThat(queue.getJobTimeout()).isEqualTo(Duration.minutes(95));
    }

    private static QueuesConfig bind(String yaml) throws Exception {
        return Jackson.newObjectMapper(new YAMLFactory()).readValue(yaml, QueuesConfig.class);
    }
}

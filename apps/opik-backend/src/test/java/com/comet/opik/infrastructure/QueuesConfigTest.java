package com.comet.opik.infrastructure;

import com.comet.opik.infrastructure.queues.Queue;
import com.comet.opik.infrastructure.queues.RqQueueConfig;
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
        assertThat(config.getQueueOrDefault(OPTIMIZER_QUEUE)).isEqualTo(RqQueueConfig.builder()
                .jobTTl(Duration.hours(2))
                .resultTtl(Duration.minutes(7))
                .failureTtl(Duration.hours(3))
                .jobTimeout(Duration.minutes(95))
                .build());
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

        assertThat(config.getQueueOrDefault(OPTIMIZER_QUEUE)).isEqualTo(RqQueueConfig.builder()
                .jobTTl(Duration.hours(2))
                .resultTtl(Duration.minutes(1))
                .failureTtl(Duration.minutes(30))
                .jobTimeout(Duration.minutes(400))
                .build());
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

        assertThat(config.getQueueOrDefault(OPTIMIZER_QUEUE)).isEqualTo(RqQueueConfig.builder()
                .jobTTl(Duration.days(14))
                .resultTtl(Duration.minutes(7))
                .failureTtl(Duration.hours(3))
                .jobTimeout(Duration.minutes(95))
                .build());
    }

    private static QueuesConfig bind(String yaml) throws Exception {
        return Jackson.newObjectMapper(new YAMLFactory()).readValue(yaml, QueuesConfig.class);
    }
}

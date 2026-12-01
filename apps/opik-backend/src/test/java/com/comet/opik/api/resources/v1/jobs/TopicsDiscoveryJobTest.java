package com.comet.opik.api.resources.v1.jobs;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** The job's plan slot. TopicsDiscoveryJobIntegrationTest runs its flow on real Redis, MySQL and ClickHouse. */
@DisplayName("topics discovery job")
class TopicsDiscoveryJobTest {

    @Test
    @DisplayName("a slot is one interval less a tenth of it, at most 1s")
    void slot() {
        assertThat(TopicsDiscoveryJob.slot(Duration.ofMinutes(5))).isEqualTo(Duration.ofMinutes(5).minusSeconds(1));
        assertThat(TopicsDiscoveryJob.slot(Duration.ofSeconds(5))).isEqualTo(Duration.ofMillis(4_500));
    }
}

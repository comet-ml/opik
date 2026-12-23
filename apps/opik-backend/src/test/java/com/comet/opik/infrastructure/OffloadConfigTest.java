package com.comet.opik.infrastructure;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OffloadConfigTest {

    private static final int SERVER_MAX_THREADS = 1024;

    @Test
    void threadCapUnsetFollowsServerMaxThreads() {
        var config = OffloadConfig.builder().build();

        assertThat(config.threadCap(SERVER_MAX_THREADS)).isEqualTo(SERVER_MAX_THREADS);
    }

    @Test
    void threadCapSetIsKept() {
        var expected = SERVER_MAX_THREADS * 2;
        var config = OffloadConfig.builder().virtualThreadsCap(expected).build();

        assertThat(config.threadCap(SERVER_MAX_THREADS)).isEqualTo(expected);
    }
}

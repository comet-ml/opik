package com.comet.opik.infrastructure;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OffloadConfigTest {

    private static final int SERVER_MAX_THREADS = 1024;

    @Test
    void threadCapUnsetFollowsServerMaxThreads() {
        assertThat(new OffloadConfig().threadCap(SERVER_MAX_THREADS)).isEqualTo(SERVER_MAX_THREADS);
    }

    @Test
    void threadCapAboveServerMaxThreadsIsKept() {
        var config = new OffloadConfig();
        config.setVirtualThreadsCap(SERVER_MAX_THREADS * 2);

        assertThat(config.threadCap(SERVER_MAX_THREADS)).isEqualTo(SERVER_MAX_THREADS * 2);
    }

    @Test
    void threadCapBelowServerMaxThreadsFailsStartup() {
        var config = new OffloadConfig();
        config.setVirtualThreadsCap(SERVER_MAX_THREADS - 1);

        assertThatThrownBy(() -> config.threadCap(SERVER_MAX_THREADS))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cap '1023', server.maxThreads '1024'");
    }
}

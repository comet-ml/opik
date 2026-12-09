package com.comet.opik.api.resources.utils;

import lombok.experimental.UtilityClass;
import org.testcontainers.containers.GenericContainer;

@UtilityClass
public class ContainerForks {

    private static final String FORK_LABEL = "com.comet.opik.test.fork";
    private static final String FORK = System.getProperty("opik.test.fork", "fork-1");

    /**
     * The label is part of the Testcontainers reuse hash, so parallel Surefire forks never share a reused database,
     * Redis stream or bucket.
     */
    public static <T extends GenericContainer<?>> T perFork(T container) {
        container.withLabel(FORK_LABEL, FORK);
        return container;
    }
}

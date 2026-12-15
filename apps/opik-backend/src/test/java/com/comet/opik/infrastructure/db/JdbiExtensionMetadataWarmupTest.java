package com.comet.opik.infrastructure.db;

import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.extension.Extensions;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class JdbiExtensionMetadataWarmupTest {

    /**
     * JDBI applies handler customizers once per method while it builds a DAO's extension metadata, so the count of
     * their calls for {@link WarmupTestDao} is the number of times its metadata was built. Attaching a DAO opens no
     * statement, so the handles run on a mock connection.
     */
    private static Jdbi jdbiCountingMetadataBuilds(AtomicInteger builds) {
        var jdbi = Jdbi.create(() -> mock(Connection.class));
        jdbi.installPlugin(new SqlObjectPlugin());
        jdbi.getConfig(Extensions.class).registerHandlerCustomizer((handler, extensionType, method) -> {
            if (extensionType == WarmupTestDao.class) {
                builds.incrementAndGet();
            }
            return handler;
        });
        return jdbi;
    }

    @Test
    void daoAttachedOnAHandleReusesTheMetadataBuiltAtStartUp() {
        var builds = new AtomicInteger();
        var jdbi = jdbiCountingMetadataBuilds(builds);

        new JdbiExtensionMetadataWarmup(jdbi).start();
        int builtAtStartUp = builds.get();
        try (var handle = jdbi.open()) {
            handle.attach(WarmupTestDao.class);
        }
        try (var handle = jdbi.open()) {
            handle.attach(WarmupTestDao.class);
        }

        assertThat(builtAtStartUp).isEqualTo(1);
        assertThat(builds.get()).isEqualTo(builtAtStartUp);
    }

    @Test
    void daoWhoseMetadataFailsToBuildIsSkippedWithoutStoppingStartUp() {
        var builds = new AtomicInteger();
        var jdbi = jdbiCountingMetadataBuilds(builds);
        jdbi.getConfig(Extensions.class).registerHandlerCustomizer((handler, extensionType, method) -> {
            if (extensionType == WarmupFailingTestDao.class) {
                throw new IllegalStateException("metadata of WarmupFailingTestDao cannot be built");
            }
            return handler;
        });

        new JdbiExtensionMetadataWarmup(jdbi).start();
        try (var handle = jdbi.open()) {
            handle.attach(WarmupTestDao.class);
        }

        assertThat(builds.get()).isEqualTo(1);
    }

    @Test
    void withoutTheWarmUpEveryHandleBuildsTheMetadataAgain() {
        var builds = new AtomicInteger();
        var jdbi = jdbiCountingMetadataBuilds(builds);

        try (var handle = jdbi.open()) {
            handle.attach(WarmupTestDao.class);
        }
        try (var handle = jdbi.open()) {
            handle.attach(WarmupTestDao.class);
        }

        assertThat(builds.get()).isEqualTo(2);
    }
}

/** A DAO the warm-up finds in the scanned package, with one method so its metadata build is counted once. */
interface WarmupTestDao {

    @SqlQuery("SELECT 1")
    int one();
}

/** A DAO whose metadata the failing test makes impossible to build. */
interface WarmupFailingTestDao {

    @SqlQuery("SELECT 1")
    int one();
}

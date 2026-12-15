package com.comet.opik.infrastructure.db;

import com.comet.opik.api.resources.utils.MySQLContainerUtils;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.extension.Extensions;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.mysql.MySQLContainer;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JdbiExtensionMetadataWarmupTest {

    private final MySQLContainer mysql = MySQLContainerUtils.newMySQLContainer();

    @BeforeAll
    void setUp() {
        mysql.start();
    }

    /**
     * JDBI applies handler customizers once per method while it builds a DAO's extension metadata, so the count of
     * their calls for {@link WarmupTestDao} is the number of times its metadata was built.
     */
    private Jdbi jdbiCountingMetadataBuilds(AtomicInteger builds) {
        var jdbi = Jdbi.create(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword())
                .installPlugin(new SqlObjectPlugin());
        jdbi.getConfig(Extensions.class).registerHandlerCustomizer((handler, extensionType, method) -> {
            if (extensionType == WarmupTestDao.class) {
                builds.incrementAndGet();
            }
            return handler;
        });
        return jdbi;
    }

    private static int queryOnANewHandle(Jdbi jdbi) {
        return jdbi.withHandle(handle -> handle.attach(WarmupTestDao.class).one());
    }

    @Test
    void daoAttachedOnAHandleReusesTheMetadataBuiltAtStartUp() {
        var builds = new AtomicInteger();
        var jdbi = jdbiCountingMetadataBuilds(builds);

        new JdbiExtensionMetadataWarmup(jdbi).start();
        int builtAtStartUp = builds.get();
        int first = queryOnANewHandle(jdbi);
        int second = queryOnANewHandle(jdbi);

        assertThat(builtAtStartUp).isEqualTo(1);
        assertThat(builds.get()).isEqualTo(builtAtStartUp);
        assertThat(first).isEqualTo(1);
        assertThat(second).isEqualTo(1);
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
        int builtAtStartUp = builds.get();
        int result = queryOnANewHandle(jdbi);

        assertThat(builtAtStartUp).isEqualTo(1);
        assertThat(builds.get()).isEqualTo(builtAtStartUp);
        assertThat(result).isEqualTo(1);
    }

    @Test
    void withoutTheWarmUpEveryHandleBuildsTheMetadataAgain() {
        var builds = new AtomicInteger();
        var jdbi = jdbiCountingMetadataBuilds(builds);

        queryOnANewHandle(jdbi);
        queryOnANewHandle(jdbi);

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

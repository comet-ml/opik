package com.comet.opik.domain.topics;

import com.comet.opik.api.resources.utils.MigrationUtils;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import org.testcontainers.clickhouse.ClickHouseContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Starts a Topics test class's containers and migrates each database as soon as it is up: the ClickHouse migration,
 * the longest setup step, starts while MySQL is still booting instead of after the MySQL migration.
 */
@UtilityClass
public class TopicsTestContainers {

    public static void startAndMigrate(@NonNull GenericContainer<?> redis, @NonNull MySQLContainer mysql,
            @NonNull ClickHouseContainer clickHouse, @NonNull Consumer<ClickHouseContainer> clickHouseMigration) {
        CompletableFuture.allOf(
                Startables.deepStart(redis),
                Startables.deepStart(mysql).thenRunAsync(() -> MigrationUtils.runMysqlDbMigration(mysql)),
                Startables.deepStart(clickHouse).thenRunAsync(() -> clickHouseMigration.accept(clickHouse)))
                .join();
    }
}

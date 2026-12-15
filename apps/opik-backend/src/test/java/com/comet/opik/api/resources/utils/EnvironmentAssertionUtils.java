package com.comet.opik.api.resources.utils;

import com.comet.opik.api.Environment;
import lombok.experimental.UtilityClass;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@UtilityClass
public class EnvironmentAssertionUtils {

    public static final String[] IGNORED_FIELDS_ENVIRONMENT = {"id", "createdAt", "lastUpdatedAt", "createdBy",
            "lastUpdatedBy"};

    public static void assertEnvironment(Environment expected, Environment actual, String userName) {
        assertThat(actual)
                .usingRecursiveComparison()
                .ignoringFields(IGNORED_FIELDS_ENVIRONMENT)
                .isEqualTo(expected);
        assertIgnoredFields(actual, userName);
    }

    public static void assertEnvironments(List<Environment> expected, List<Environment> actual, String userName) {
        assertThat(actual)
                .usingRecursiveComparison()
                .ignoringFields(IGNORED_FIELDS_ENVIRONMENT)
                .ignoringCollectionOrder()
                .isEqualTo(expected);
        actual.forEach(environment -> assertIgnoredFields(environment, userName));
    }

    private static void assertIgnoredFields(Environment actual, String userName) {
        assertThat(actual.id()).isNotNull();
        assertThat(actual.createdBy()).isEqualTo(userName);
        assertThat(actual.lastUpdatedBy()).isEqualTo(userName);
        assertThat(actual.createdAt()).isNotNull().isInstanceOf(Instant.class);
        assertThat(actual.lastUpdatedAt()).isNotNull().isInstanceOf(Instant.class);
    }
}

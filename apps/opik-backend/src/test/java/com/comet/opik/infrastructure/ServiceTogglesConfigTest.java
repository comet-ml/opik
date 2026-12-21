package com.comet.opik.infrastructure;

import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class ServiceTogglesConfigTest {

    private static final String USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(20);
    private static final String OTHER_USER = "user-" + RandomStringUtils.secure().nextAlphanumeric(20);

    static Stream<Arguments> pythonEvaluatorUsersEnvironments() {
        return Stream.of(
                arguments(Map.of(), Set.of()),
                arguments(Map.of("TOGGLE_PYTHON_EVALUATOR_USERS", ""), Set.of()),
                arguments(Map.of("TOGGLE_PYTHON_EVALUATOR_USERS", "*"), Set.of("*")),
                arguments(Map.of("TOGGLE_PYTHON_EVALUATOR_USERS", "*,%s".formatted(USER)), Set.of("*", USER)),
                arguments(Map.of("TOGGLE_PYTHON_EVALUATOR_USERS", " %s , %s ".formatted(USER, OTHER_USER)),
                        Set.of(USER, OTHER_USER)));
    }

    @ParameterizedTest
    @MethodSource("pythonEvaluatorUsersEnvironments")
    void pythonEvaluatorUsersBindsFromTheEnvironment(Map<String, String> environment, Set<String> expected)
            throws Exception {
        assertThat(ShippedConfig.load(environment).getServiceToggles().getPythonEvaluatorUsers()).isEqualTo(expected);
    }

    static Stream<Arguments> pythonEvaluatorAllowed() {
        return Stream.of(
                arguments(true, Set.of(USER), USER, true),
                arguments(true, Set.of(USER), OTHER_USER, false),
                arguments(true, Set.of(USER), null, false),
                arguments(true, Set.of("*"), USER, true),
                arguments(true, Set.of("*"), null, true),
                arguments(true, Set.of(), USER, false),
                arguments(false, Set.of(USER), USER, false),
                arguments(false, Set.of("*"), USER, false));
    }

    @ParameterizedTest(name = "enabled {0}, users {1}, user {2} -> {3}")
    @MethodSource("pythonEvaluatorAllowed")
    void isPythonEvaluatorAllowed(boolean enabled, Set<String> users, String userName, boolean expected) {
        var toggles = new ServiceTogglesConfig();
        toggles.setPythonEvaluatorEnabled(enabled);
        toggles.setPythonEvaluatorUsers(users);

        assertThat(toggles.isPythonEvaluatorAllowed(userName)).isEqualTo(expected);
    }

    @Test
    void isPythonEvaluatorAllowedMatchesUserNamesExactly() {
        var toggles = new ServiceTogglesConfig();
        toggles.setPythonEvaluatorEnabled(true);
        toggles.setPythonEvaluatorUsers(Set.of(USER));

        assertThat(toggles.isPythonEvaluatorAllowed(USER.toUpperCase())).isFalse();
    }
}

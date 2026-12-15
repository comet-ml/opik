package com.comet.opik.infrastructure;

import jakarta.ws.rs.ForbiddenException;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FeatureFlagsTest {

    private static FeatureFlags featureFlags(boolean guardrailsValidationsEnabled) {
        var configuration = new OpikConfiguration();
        configuration.getServiceToggles().setGuardrailsValidationsEnabled(guardrailsValidationsEnabled);
        return new FeatureFlags(configuration);
    }

    @Test
    void guardrailsValidationsOffIsForbidden() {
        var featureFlags = featureFlags(false);

        assertThat(featureFlags.isGuardrailsValidationsEnabled()).isFalse();
        assertThatThrownBy(featureFlags::checkGuardrailsValidationsEnabled)
                .isInstanceOf(ForbiddenException.class)
                .hasMessage("Guardrails validation service is not enabled");
    }

    @Test
    void guardrailsValidationsOnPasses() {
        var featureFlags = featureFlags(true);

        assertThat(featureFlags.isGuardrailsValidationsEnabled()).isTrue();
        assertThatCode(featureFlags::checkGuardrailsValidationsEnabled).doesNotThrowAnyException();
    }

    @Test
    void guardrailsFineTuningOffIsForbiddenEvenWithValidationsOn() {
        var featureFlags = featureFlags(true);

        assertThatThrownBy(featureFlags::checkGuardrailsFineTuningEnabled)
                .isInstanceOf(ForbiddenException.class)
                .hasMessage("Guardrail fine-tuning is not enabled");
    }

    @Test
    void guardrailsFineTuningOnPasses() {
        var configuration = new OpikConfiguration();
        configuration.getServiceToggles().setGuardrailsFineTuningEnabled(true);

        assertThatCode(new FeatureFlags(configuration)::checkGuardrailsFineTuningEnabled).doesNotThrowAnyException();
    }

    private static OpikConfiguration customRatesOn(String organizations) {
        var configuration = new OpikConfiguration();
        configuration.getServiceToggles().setModelPricesEnabled(true);
        configuration.getServiceToggles().setCustomRatesEnabled(true);
        configuration.getServiceToggles().setCustomRatesOrganizations(organizations);
        return configuration;
    }

    private static String randomOrganization() {
        return RandomStringUtils.secure().nextAlphanumeric(16).toLowerCase(Locale.ROOT);
    }

    @Test
    void customRatesAreOnForEveryListedOrganizationEvenWithSpacesAroundIt() {
        String first = randomOrganization();
        String second = randomOrganization();
        var featureFlags = new FeatureFlags(customRatesOn(" %s , %s ".formatted(first, second)));

        assertThat(featureFlags.isCustomRatesEnabled(first)).isTrue();
        assertThat(featureFlags.isCustomRatesEnabled(second)).isTrue();
    }

    @Test
    void customRatesAreOffForAnOrganizationNotListedExactly() {
        String listed = randomOrganization();
        var featureFlags = new FeatureFlags(customRatesOn(listed));

        assertThat(featureFlags.isCustomRatesEnabled(randomOrganization())).isFalse();
        assertThat(featureFlags.isCustomRatesEnabled(listed.toUpperCase(Locale.ROOT))).isFalse();
        assertThat(featureFlags.isCustomRatesEnabled(listed.substring(1))).isFalse();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void aBlankListTurnsCustomRatesOnForEveryOrganization(String organizations) {
        assertThat(new FeatureFlags(customRatesOn(organizations)).isCustomRatesEnabled(randomOrganization()))
                .isTrue();
    }

    @ParameterizedTest(name = "model prices {0}, custom rates {1}")
    @CsvSource({"false, true", "true, false"})
    void customRatesAreOffForAListedOrganizationWhileEitherToggleIsOff(boolean modelPricesEnabled,
            boolean customRatesEnabled) {
        String organization = randomOrganization();
        var configuration = customRatesOn(organization);
        configuration.getServiceToggles().setModelPricesEnabled(modelPricesEnabled);
        configuration.getServiceToggles().setCustomRatesEnabled(customRatesEnabled);

        assertThat(new FeatureFlags(configuration).isCustomRatesEnabled(organization)).isFalse();
    }

    @Test
    void anOrganizationListSetLaterIsReadAgain() {
        String first = randomOrganization();
        String second = randomOrganization();
        var configuration = customRatesOn(first);
        var featureFlags = new FeatureFlags(configuration);
        assertThat(featureFlags.isCustomRatesEnabled(second)).isFalse();

        configuration.getServiceToggles().setCustomRatesOrganizations(second);

        assertThat(featureFlags.isCustomRatesEnabled(second)).isTrue();
        assertThat(featureFlags.isCustomRatesEnabled(first)).isFalse();
    }
}

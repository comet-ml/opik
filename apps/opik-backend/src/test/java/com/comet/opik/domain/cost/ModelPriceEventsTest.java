package com.comet.opik.domain.cost;

import com.comet.opik.domain.IdGenerator;
import com.comet.opik.domain.TestIdGeneratorFactory;
import com.comet.opik.domain.cost.CustomModelPriceValidator.Code;
import com.comet.opik.domain.cost.CustomModelPriceValidator.Problem;
import com.comet.opik.infrastructure.http.CorsFactory;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import org.apache.commons.lang3.RandomStringUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class ModelPriceEventsTest {

    private static final IdGenerator ID_GENERATOR = TestIdGeneratorFactory.create();
    private static final String WORKSPACE_ID = UUID.randomUUID().toString();
    private static final String ORGANIZATION_ID = UUID.randomUUID().toString();
    private static final String MODEL = randomName();

    private static String randomName() {
        return RandomStringUtils.secure().nextAlphanumeric(10).toLowerCase(Locale.ROOT);
    }

    private static ModelPriceReplaceEvent replace(boolean dryRun) {
        return ModelPriceReplaceEvent.builder()
                .workspaceId(WORKSPACE_ID)
                .userName(randomName())
                .client(ModelPriceEventClient.SDK)
                .rowCount(3)
                .dryRun(dryRun)
                .build();
    }

    @Test
    void eventRefusesAMissingWorkspaceUserOrClient() {
        var builder = replace(false).toBuilder();

        assertThatThrownBy(() -> builder.workspaceId(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("workspaceId");
        assertThatThrownBy(() -> builder.userName(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("userName");
        assertThatThrownBy(() -> builder.client(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("client");
        assertThatThrownBy(() -> new ModelPriceReplaceEvent(null, "someone", ModelPriceEventClient.API, 1, false))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("workspaceId");
    }

    private static CustomModelPrice fixed(String model) {
        return CustomModelPrice.builder()
                .modelName(model)
                .provider("openai")
                .kind(CustomModelPrice.Kind.FIXED)
                .inputPerMillion(new BigDecimal("1.25"))
                .build();
    }

    private static CustomModelPrice alias(String model) {
        return CustomModelPrice.builder()
                .modelName(model)
                .provider(CustomModelPrice.ANY_PROVIDER)
                .kind(CustomModelPrice.Kind.ALIAS)
                .aliasModelName("gpt-5")
                .aliasProvider(CustomModelPrice.SPAN_PROVIDER)
                .build();
    }

    private static ModelPriceRow stored(CustomModelPrice price) {
        return ModelPriceRow.builder()
                .id(ID_GENERATOR.generateId())
                .price(price)
                .note("internal gateway for " + price.modelName())
                .createdAt(Instant.EPOCH)
                .createdBy("someone")
                .lastUpdatedAt(Instant.EPOCH)
                .lastUpdatedBy("someone")
                .build();
    }

    private static Problem problem(Code code) {
        return Problem.builder().row(0).field("model").code(code).message("'%s' has a problem".formatted(MODEL))
                .build();
    }

    private static ModelPriceReplaceResult result(boolean saved) {
        var updatedFrom = stored(fixed(randomName()));
        return ModelPriceReplaceResult.builder()
                .version(7)
                .saved(saved)
                .diff(ModelPriceDiff.builder()
                        .created(List.of(ModelPriceDraft.builder().price(fixed(MODEL)).note("a note").build()))
                        .updated(List.of(ModelPriceChange.builder()
                                .before(updatedFrom)
                                .after(ModelPriceDraft.builder().price(alias(updatedFrom.price().modelName())).build())
                                .build()))
                        .deleted(List.of(stored(alias(randomName())), stored(fixed(randomName()))))
                        .unchanged(List.of(stored(fixed(randomName()))))
                        .build())
                .fieldDiff(ModelPriceFieldDiff.NONE)
                .warnings(List.of(problem(Code.SHADOWS_BUILTIN), problem(Code.NAME_NORMALIZED),
                        problem(Code.SHADOWS_BUILTIN)))
                .build();
    }

    @Test
    void savedCountsTheChangeAndTheKindsOfTheListItLeaves() {
        var properties = ModelPriceEvents.replacedProperties(replace(false), ORGANIZATION_ID, result(true));

        assertThat(properties).isEqualTo(Map.ofEntries(
                Map.entry("workspace_id", WORKSPACE_ID),
                Map.entry("organization_id", ORGANIZATION_ID),
                Map.entry("client", "sdk"),
                Map.entry("row_count", "3"),
                Map.entry("list_version", "7"),
                Map.entry("created_count", "1"),
                Map.entry("updated_count", "1"),
                Map.entry("deleted_count", "2"),
                Map.entry("unchanged_count", "1"),
                Map.entry("fixed_count", "2"),
                Map.entry("alias_count", "1"),
                Map.entry("warning_count", "3"),
                Map.entry("warning_codes", "name_normalized,shadows_builtin"),
                Map.entry("changed", "true")));
    }

    @Test
    void savedWithNothingToChangeSaysSo() {
        var properties = ModelPriceEvents.replacedProperties(replace(false), ORGANIZATION_ID, result(false));

        assertThat(properties).containsEntry("changed", "false");
    }

    @Test
    void previewedLeavesOutChanged() {
        var properties = ModelPriceEvents.replacedProperties(replace(true), ORGANIZATION_ID, result(false));

        assertThat(properties)
                .containsEntry("list_version", "7")
                .containsEntry("created_count", "1")
                .doesNotContainKey("changed");
    }

    @Test
    void rejectedForInvalidRowsSendsTheCodesNotTheMessages() {
        var validation = CustomModelPriceValidator.Result.builder()
                .rows(List.of())
                .errors(List.of(problem(Code.NO_PRICE), problem(Code.DUPLICATE_ROW), problem(Code.NO_PRICE)))
                .warnings(List.of(problem(Code.SHADOWS_BUILTIN)))
                .build();

        var properties = ModelPriceEvents.rejectedProperties(replace(true), ORGANIZATION_ID,
                new ModelPriceValidationException(validation));

        assertThat(properties).contains(Map.ofEntries(
                Map.entry("workspace_id", WORKSPACE_ID),
                Map.entry("organization_id", ORGANIZATION_ID),
                Map.entry("client", "sdk"),
                Map.entry("row_count", "3"),
                Map.entry("dry_run", "true"),
                Map.entry("status", "422"),
                Map.entry("error_count", "3"),
                Map.entry("error_codes", "duplicate_row,no_price"),
                Map.entry("warning_count", "1"),
                Map.entry("warning_codes", "shadows_builtin")));
    }

    @Test
    void rejectedForAVersionConflict() {
        var properties = ModelPriceEvents.rejectedProperties(replace(false), ORGANIZATION_ID,
                new ClientErrorException("changed", Response.Status.CONFLICT));

        assertThat(properties).contains(Map.of(
                "workspace_id", WORKSPACE_ID,
                "organization_id", ORGANIZATION_ID,
                "client", "sdk",
                "row_count", "3",
                "dry_run", "false",
                "status", "409"));
    }

    static Stream<Throwable> rejectedIgnoresOtherErrors() {
        return Stream.of(
                new ForbiddenException(),
                new ClientErrorException(Response.Status.TOO_MANY_REQUESTS),
                new IllegalStateException("database down"));
    }

    @ParameterizedTest
    @MethodSource
    void rejectedIgnoresOtherErrors(Throwable error) {
        assertThat(ModelPriceEvents.rejectedProperties(replace(false), ORGANIZATION_ID, error)).isEmpty();
    }

    private static MultivaluedMap<String, String> headers(Map<String, String> values) {
        var headers = new MultivaluedHashMap<String, String>();
        values.forEach(headers::add);
        return headers;
    }

    static Stream<Arguments> clientOf() {
        return Stream.of(
                arguments(headers(Map.of(CorsFactory.OPIK_BROWSER_ID_HEADER, UUID.randomUUID().toString())),
                        ModelPriceEventClient.OPIK_UI),
                arguments(headers(Map.of(CorsFactory.OPIK_CLIENT_ID_HEADER, "a".repeat(64))),
                        ModelPriceEventClient.SDK),
                arguments(headers(Map.of(CorsFactory.OPIK_BROWSER_ID_HEADER, UUID.randomUUID().toString(),
                        CorsFactory.OPIK_CLIENT_ID_HEADER, "a".repeat(64))), ModelPriceEventClient.OPIK_UI),
                arguments(headers(Map.of(CorsFactory.OPIK_CLIENT_ID_HEADER, " ")), ModelPriceEventClient.API),
                arguments(headers(Map.of(CorsFactory.OPIK_BROWSER_ID_HEADER, "not-a-uuid",
                        CorsFactory.OPIK_CLIENT_ID_HEADER, "A".repeat(64))), ModelPriceEventClient.API),
                arguments(headers(Map.of()), ModelPriceEventClient.API),
                arguments(null, ModelPriceEventClient.API));
    }

    @ParameterizedTest
    @MethodSource
    void clientOf(MultivaluedMap<String, String> headers, ModelPriceEventClient expected) {
        assertThat(ModelPriceEvents.clientOf(headers)).isEqualTo(expected);
    }
}

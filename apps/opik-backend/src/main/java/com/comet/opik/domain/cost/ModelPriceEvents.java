package com.comet.opik.domain.cost;

import com.comet.opik.infrastructure.bi.AnalyticsService;
import com.comet.opik.infrastructure.http.CorsFactory;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import reactor.core.scheduler.Schedulers;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Product analytics for replacing an organization's price list. Counts and codes only: model and provider names can
 * be a customer's internal gateway names, so nothing typed into a row is ever sent.
 */
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class ModelPriceEvents {

    public static final String SAVED = "opik_model_prices_saved";
    public static final String PREVIEWED = "opik_model_prices_previewed";
    public static final String REJECTED = "opik_model_prices_rejected";

    private final @NonNull AnalyticsService analyticsService;

    @Getter
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public enum Client {
        OPIK_UI("opik_ui"),
        SDK("sdk"),
        API("api");

        private final String value;
    }

    @Builder(toBuilder = true)
    public record Replace(String workspaceId, String userName, Client client, int rowCount, boolean dryRun) {
    }

    // From headers the clients already send for ActiveClientsFilter. Any caller can set them, so this splits usage
    // and must never decide access.
    public static Client clientOf(MultivaluedMap<String, String> headers) {
        if (headers == null) {
            return Client.API;
        }
        if (StringUtils.isNotBlank(headers.getFirst(CorsFactory.OPIK_BROWSER_ID_HEADER))) {
            return Client.OPIK_UI;
        }
        if (StringUtils.isNotBlank(headers.getFirst(CorsFactory.OPIK_CLIENT_ID_HEADER))) {
            return Client.SDK;
        }
        return Client.API;
    }

    // Called from the save's reactive chain, which can end on a Redis client thread that nothing may block. The work
    // moves off it, which also keeps an analytics bug from failing the save.
    public void replaced(Replace replace, String organizationId, ModelPriceReplaceResult result) {
        Schedulers.boundedElastic().schedule(() -> analyticsService.trackEvent(
                replace.dryRun() ? PREVIEWED : SAVED,
                replacedProperties(replace, organizationId, result),
                replace.userName()));
    }

    public void rejected(Replace replace, String organizationId, Throwable error) {
        Schedulers.boundedElastic().schedule(() -> rejectedProperties(replace, organizationId, error)
                .ifPresent(properties -> analyticsService.trackEvent(REJECTED, properties, replace.userName())));
    }

    static Map<String, String> replacedProperties(Replace replace, String organizationId,
            ModelPriceReplaceResult result) {
        var diff = result.diff();
        Map<CustomModelPrice.Kind, Long> kinds = Stream.of(
                diff.created().stream().map(ModelPriceDraft::price),
                diff.updated().stream().map(change -> change.after().price()),
                diff.unchanged().stream().map(ModelPriceRow::price))
                .flatMap(Function.identity())
                .collect(Collectors.groupingBy(CustomModelPrice::kind, Collectors.counting()));
        var properties = commonProperties(replace, organizationId);
        properties.put("list_version", String.valueOf(result.version()));
        properties.put("created_count", String.valueOf(diff.created().size()));
        properties.put("updated_count", String.valueOf(diff.updated().size()));
        properties.put("deleted_count", String.valueOf(diff.deleted().size()));
        properties.put("unchanged_count", String.valueOf(diff.unchanged().size()));
        properties.put("fixed_count", String.valueOf(kinds.getOrDefault(CustomModelPrice.Kind.FIXED, 0L)));
        properties.put("alias_count", String.valueOf(kinds.getOrDefault(CustomModelPrice.Kind.ALIAS, 0L)));
        properties.putAll(problemProperties("warning", result.warnings()));
        if (!replace.dryRun()) {
            properties.put("changed", String.valueOf(result.saved()));
        }
        return properties;
    }

    static Optional<Map<String, String>> rejectedProperties(Replace replace, String organizationId,
            Throwable error) {
        var properties = commonProperties(replace, organizationId);
        properties.put("dry_run", String.valueOf(replace.dryRun()));
        if (error instanceof ModelPriceValidationException invalid) {
            properties.put("status", "422");
            properties.putAll(problemProperties("error", invalid.getResult().errors()));
            properties.putAll(problemProperties("warning", invalid.getResult().warnings()));
            return Optional.of(properties);
        }
        if (error instanceof ClientErrorException conflict
                && conflict.getResponse().getStatus() == Response.Status.CONFLICT.getStatusCode()) {
            properties.put("status", "409");
            return Optional.of(properties);
        }
        return Optional.empty();
    }

    private static Map<String, String> commonProperties(Replace replace, String organizationId) {
        var properties = new HashMap<String, String>();
        properties.put("workspace_id", replace.workspaceId());
        properties.put("organization_id", organizationId);
        properties.put("client", replace.client() == null ? Client.API.getValue() : replace.client().getValue());
        properties.put("row_count", String.valueOf(replace.rowCount()));
        return properties;
    }

    // Only the codes: a problem's message quotes the model and provider names it is about.
    private static Map<String, String> problemProperties(String kind,
            List<CustomModelPriceValidator.Problem> problems) {
        return Map.of(
                kind + "_count", String.valueOf(problems.size()),
                kind + "_codes", problems.stream()
                        .map(problem -> problem.code().value())
                        .distinct()
                        .sorted()
                        .collect(Collectors.joining(",")));
    }
}

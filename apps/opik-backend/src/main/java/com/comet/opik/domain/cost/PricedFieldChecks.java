package com.comet.opik.domain.cost;

import com.comet.opik.domain.cost.CustomModelPriceValidator.Code;
import com.comet.opik.domain.cost.CustomModelPriceValidator.Problem;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Builder;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.StringUtils;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The checks on priced fields and on the custom rates a row sets. Shapes are checked with the rest of the request;
 * whether each rate names a field is checked again under the list lock ({@link #checkRateFields}), as a request may
 * leave the saved fields as they are.
 */
@UtilityClass
class PricedFieldChecks {

    static final int MAX_FIELDS = 50;
    static final int MAX_RATES_PER_ROW = 20;
    static final int MAX_FIELD_KEY_LENGTH = 100;
    static final int MAX_LABEL_LENGTH = 100;
    static final long MAX_RATE_PER = 1_000_000_000L;
    static final BigDecimal MAX_RATE = new BigDecimal("1000000");
    static final String ORIGINAL_USAGE_PREFIX = "original_usage.";

    static final String FIELDS = "fields";
    static final String CUSTOM_RATES = "custom_rates";
    private static final String FIELD_KEY = "field_key";
    private static final String RATE = "rate";
    private static final String LABEL = "label";
    private static final String CATEGORY = "category";
    private static final String UNIT = "unit";
    private static final String RATE_PER = "rate_per";
    private static final String PART_OF = "part_of";
    private static final String NOTE = "note";
    private static final Set<String> FIELD_PROPERTIES = Set.of(FIELD_KEY, LABEL, CATEGORY, UNIT, RATE_PER, PART_OF,
            NOTE);
    // What a listed field also carries, so fields read from the API can be sent back unchanged.
    private static final Set<String> FIELD_READ_ONLY = Set.of("id", "created_at", "created_by", "last_updated_at",
            "last_updated_by");
    private static final Set<String> RATE_PROPERTIES = Set.of(FIELD_KEY, RATE);

    private static final Pattern FIELD_KEY_PATTERN = Pattern.compile("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*");
    private static final Pattern CAMEL_CASE_BOUNDARY = Pattern.compile("([a-z0-9])([A-Z])");
    private static final List<String> NAMESPACES = List.of("gen_ai.usage.", "llm.token_count.");

    /**
     * The keys the usage parsers already bill as tokens (domain/token_usage/format), in their normalized form. A field
     * on one would bill those tokens twice. Matched after the same normalization the parsers use, so camelCase and
     * namespaced spellings are reserved too.
     */
    static final Set<String> RESERVED_USAGE_KEYS = Set.of(
            "input_tokens", "output_tokens", "prompt_tokens", "completion_tokens", "total_tokens", "total",
            "cache_creation_input_tokens", "cache_read_input_tokens", "cache_creation.input_tokens",
            "cache_read.input_tokens", "cache_creation_tokens", "cache_read_tokens", "cache_write_input_tokens",
            "cache_write_tokens", "cached_tokens", "cached_content_token_count", "candidates_token_count",
            "prompt_token_count", "thoughts_token_count", "tool_use_prompt_token_count", "total_token_count",
            "prompt_cache_hit_tokens", "prompt_cache_miss_tokens", "generation_token_count",
            "reasoning.output_tokens", "completion_tokens_details.audio_tokens",
            "completion_tokens_details.reasoning_tokens", "completion_tokens_details.text_tokens",
            "input_tokens_details.audio_tokens", "input_tokens_details.cached_tokens",
            "input_tokens_details.text_tokens", "output_tokens_details.audio_tokens",
            "output_tokens_details.reasoning_tokens", "output_tokens_details.text_tokens",
            "prompt_tokens_details.audio_tokens", "prompt_tokens_details.cache_creation_tokens",
            "prompt_tokens_details.cache_write_tokens", "prompt_tokens_details.cached_tokens",
            "prompt_tokens_details.text_tokens", "completion_details.audio", "completion_details.reasoning",
            "prompt_details.audio", "prompt_details.cache_read", "prompt_details.cache_write");

    @Builder(toBuilder = true)
    record ParsedRates(@NonNull List<CustomRate> rates, boolean omitted) {
    }

    // ----- rates on a row

    ParsedRates parseRates(int index, JsonNode row, boolean customRatesEnabled, List<Problem> errors) {
        JsonNode value = row.get(CUSTOM_RATES);
        if (value == null || value.isNull()) {
            return ParsedRates.builder().rates(List.of()).omitted(true).build();
        }
        if (!value.isArray()) {
            errors.add(problem(index, CUSTOM_RATES, Code.NOT_A_LIST, "custom_rates must be a list"));
            return ParsedRates.builder().rates(List.of()).omitted(false).build();
        }
        if (!customRatesEnabled) {
            if (!value.isEmpty()) {
                errors.add(problem(index, CUSTOM_RATES, Code.CUSTOM_RATES_DISABLED,
                        "Custom rates are off for this organization, so a row can't set them"));
            }
            // An empty list keeps the saved rates too: while the toggle is off they are hidden, not cleared.
            return ParsedRates.builder().rates(List.of()).omitted(true).build();
        }
        if (value.size() > MAX_RATES_PER_ROW) {
            errors.add(problem(index, CUSTOM_RATES, Code.TOO_MANY_RATES,
                    "A row can set at most %d custom rates, got %d".formatted(MAX_RATES_PER_ROW, value.size())));
            return ParsedRates.builder().rates(List.of()).omitted(false).build();
        }
        var rates = new ArrayList<CustomRate>();
        Map<String, Integer> firstByKey = new HashMap<>();
        for (int i = 0; i < value.size(); i++) {
            String path = "%s[%d]".formatted(CUSTOM_RATES, i);
            JsonNode rate = value.get(i);
            if (rate == null || !rate.isObject()) {
                errors.add(problem(index, path, Code.NOT_AN_OBJECT, "Each custom rate must be a JSON object"));
                continue;
            }
            unknownProperties(index, path, rate, RATE_PROPERTIES, Set.of(), errors);
            Optional<String> key = fieldKey(index, path + "." + FIELD_KEY, rate, false, errors);
            Optional<BigDecimal> amount = rate(index, path + "." + RATE, rate.get(RATE), errors);
            if (key.isEmpty() || amount.isEmpty()) {
                continue;
            }
            // As with a cache price, 0 can't mean free on a token slice: the calculator bills the slice as text then.
            if (amount.get().signum() == 0
                    && ModelPriceField.builtIn(key.get()).filter(BuiltInPricedField::splitsTokens).isPresent()) {
                errors.add(problem(index, path + "." + RATE, Code.RATE_NOT_POSITIVE,
                        "%s.%s must be above 0 for '%s'; leave the rate out to keep the built-in price"
                                .formatted(path, RATE, key.get())));
                continue;
            }
            Integer first = firstByKey.putIfAbsent(key.get(), i);
            if (first != null) {
                errors.add(problem(index, path + "." + FIELD_KEY, Code.DUPLICATE_FIELD,
                        "custom_rates[%d] already rates '%s'".formatted(first, key.get())));
                continue;
            }
            rates.add(CustomRate.builder().fieldKey(key.get()).rate(amount.get()).build());
        }
        return ParsedRates.builder().rates(List.copyOf(rates)).omitted(false).build();
    }

    private Optional<BigDecimal> rate(int index, String path, @Nullable JsonNode value, List<Problem> errors) {
        if (value == null || value.isNull()) {
            errors.add(problem(index, path, Code.NOT_A_NUMBER, "Each custom rate needs a rate"));
            return Optional.empty();
        }
        BigDecimal rate;
        try {
            if (value.isNumber()) {
                rate = value.decimalValue();
            } else
                if (value.isTextual()
                        && value.asText().trim().length() <= CustomModelPriceValidator.MAX_PRICE_TEXT_LENGTH) {
                            rate = new BigDecimal(value.asText().trim());
                        } else {
                            throw new NumberFormatException();
                        }
        } catch (NumberFormatException exception) {
            errors.add(problem(index, path, Code.NOT_A_NUMBER, "%s must be a number".formatted(path)));
            return Optional.empty();
        }
        int before = errors.size();
        if (rate.stripTrailingZeros().scale() > CustomModelPriceValidator.MAX_DECIMALS) {
            errors.add(problem(index, path, Code.TOO_MANY_DECIMALS,
                    "%s has more than %d decimals".formatted(path, CustomModelPriceValidator.MAX_DECIMALS)));
        }
        if (rate.signum() < 0) {
            errors.add(problem(index, path, Code.NEGATIVE_PRICE, "%s can't be negative".formatted(path)));
        }
        if (rate.compareTo(MAX_RATE) > 0) {
            errors.add(problem(index, path, Code.PRICE_TOO_HIGH,
                    "%s is over %s".formatted(path, MAX_RATE.toPlainString())));
        }
        return errors.size() == before ? Optional.of(rate) : Optional.empty();
    }

    // ----- fields

    /** The fields to save, or empty when any has an error. */
    List<ModelPriceField> parseFields(@NonNull List<JsonNode> nodes, boolean customRatesEnabled,
            List<Problem> errors) {
        if (!customRatesEnabled) {
            errors.add(problem(null, FIELDS, Code.CUSTOM_RATES_DISABLED,
                    "Custom rates are off for this organization, so fields can't be saved"));
            return List.of();
        }
        if (nodes.size() > MAX_FIELDS) {
            errors.add(problem(null, FIELDS, Code.TOO_MANY_FIELDS,
                    "At most %d fields can be saved, got %d".formatted(MAX_FIELDS, nodes.size())));
            return List.of();
        }
        int errorsBefore = errors.size();
        Map<String, Integer> firstByKey = new LinkedHashMap<>();
        var fields = new ArrayList<ModelPriceField>();
        for (int i = 0; i < nodes.size(); i++) {
            String path = "%s[%d]".formatted(FIELDS, i);
            parseField(path, nodes.get(i), errors).ifPresent(field -> {
                Integer first = firstByKey.putIfAbsent(field.fieldKey(), fields.size());
                if (first != null) {
                    errors.add(problem(null, path + "." + FIELD_KEY, Code.DUPLICATE_FIELD,
                            "Another field already reads '%s'".formatted(field.fieldKey())));
                } else {
                    fields.add(field);
                }
            });
        }
        return errors.size() == errorsBefore ? List.copyOf(fields) : List.of();
    }

    private Optional<ModelPriceField> parseField(String path, JsonNode node, List<Problem> errors) {
        if (node == null || !node.isObject()) {
            errors.add(problem(null, path, Code.NOT_AN_OBJECT, "Each field must be a JSON object"));
            return Optional.empty();
        }
        int before = errors.size();
        unknownProperties(null, path, node, FIELD_PROPERTIES, FIELD_READ_ONLY, errors);
        Optional<String> key = fieldKey(null, path + "." + FIELD_KEY, node, true, errors);
        Optional<String> label = text(path + "." + LABEL, node.get(LABEL), errors)
                .map(StringUtils::strip);
        if (label.filter(StringUtils::isNotEmpty).isEmpty() && (!isSet(node, LABEL) || label.isPresent())) {
            errors.add(problem(null, path + "." + LABEL, Code.MISSING_LABEL, "Every field needs a label"));
        }
        label.filter(text -> text.length() > MAX_LABEL_LENGTH).ifPresent(text -> errors.add(problem(null,
                path + "." + LABEL, Code.NAME_TOO_LONG, "The label is %d characters, at most %d"
                        .formatted(text.length(), MAX_LABEL_LENGTH))));
        label.filter(text -> text.codePoints().anyMatch(Character::isISOControl)).ifPresent(text -> errors.add(
                problem(null, path + "." + LABEL, Code.CONTROL_CHARACTERS,
                        "The label can't contain control characters")));
        Optional<PricedFieldCategory> category = enumValue(path + "." + CATEGORY, node.get(CATEGORY),
                PricedFieldCategory.values(), PricedFieldCategory::getValue, Code.UNKNOWN_CATEGORY, errors);
        Optional<PricedFieldUnit> unit = enumValue(path + "." + UNIT, node.get(UNIT),
                PricedFieldUnit.values(), PricedFieldUnit::getValue, Code.UNKNOWN_UNIT, errors);
        if (!isSet(node, UNIT)) {
            errors.add(problem(null, path + "." + UNIT, Code.UNKNOWN_UNIT, "Every field needs a unit: %s"
                    .formatted(valuesOf(PricedFieldUnit.values(), PricedFieldUnit::getValue))));
        }
        long ratePer = ratePer(path + "." + RATE_PER, node.get(RATE_PER), errors);
        Optional<UnitRatePartOf> partOf = enumValue(path + "." + PART_OF, node.get(PART_OF),
                UnitRatePartOf.values(), UnitRatePartOf::getValue,
                Code.UNKNOWN_PART_OF, errors);
        if (partOf.filter(value -> value != UnitRatePartOf.NONE).isPresent()
                && unit.filter(value -> value != PricedFieldUnit.TOKEN).isPresent()) {
            errors.add(problem(null, path + "." + PART_OF, Code.PART_OF_NEEDS_TOKENS,
                    "Only a field that counts tokens can be counted inside input or output tokens"));
        }
        Optional<String> note = text(path + "." + NOTE, node.get(NOTE), errors);
        note.filter(text -> text.length() > CustomModelPriceValidator.MAX_NOTE_LENGTH).ifPresent(text -> errors.add(
                problem(null, path + "." + NOTE, Code.NOTE_TOO_LONG, "The note is %d characters, at most %d"
                        .formatted(text.length(), CustomModelPriceValidator.MAX_NOTE_LENGTH))));
        if (errors.size() != before || key.isEmpty() || label.isEmpty() || unit.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(ModelPriceField.builder()
                .fieldKey(key.get())
                .label(label.get())
                .category(category.orElse(PricedFieldCategory.OTHER))
                .unit(unit.get())
                .ratePer(ratePer)
                .partOf(partOf.orElse(UnitRatePartOf.NONE))
                .note(note.orElse(null))
                .build());
    }

    private long ratePer(String path, @Nullable JsonNode value, List<Problem> errors) {
        if (value == null || value.isNull()) {
            return 1;
        }
        if (!value.isIntegralNumber() || value.asLong() < 1 || value.asLong() > MAX_RATE_PER) {
            errors.add(problem(null, path, Code.INVALID_RATE_PER,
                    "rate_per is a whole number from 1 to %d".formatted(MAX_RATE_PER)));
            return 1;
        }
        return value.asLong();
    }

    /**
     * A usage key as spans carry it: case kept, an {@code original_usage.} prefix dropped (span usage is stored without
     * it). For a field, also not one the usage parsers or a built-in field already bill.
     */
    private Optional<String> fieldKey(@Nullable Integer index, String path, JsonNode node, boolean forField,
            List<Problem> errors) {
        Optional<String> sent = text(index, path, node.get(FIELD_KEY), errors);
        if (sent.isEmpty()) {
            if (!isSet(node, FIELD_KEY)) {
                errors.add(problem(index, path, Code.INVALID_FIELD_KEY, "A field_key is required"));
            }
            return Optional.empty();
        }
        String key = StringUtils.removeStart(sent.get().strip(), ORIGINAL_USAGE_PREFIX);
        if (key.isEmpty() || key.length() > MAX_FIELD_KEY_LENGTH || !FIELD_KEY_PATTERN.matcher(key).matches()) {
            errors.add(problem(index, path, Code.INVALID_FIELD_KEY,
                    "A usage key is up to %d letters, digits and underscores, in parts joined by dots"
                            .formatted(MAX_FIELD_KEY_LENGTH)));
            return Optional.empty();
        }
        if (forField && isReserved(key)) {
            errors.add(problem(index, path, Code.RESERVED_KEY, ModelPriceField.BUILT_IN_KEYS.containsKey(key)
                    ? "'%s' is a built-in field: set its rate on a row without defining it".formatted(key)
                    : "'%s' is already billed as tokens, so a field on it would bill them twice".formatted(key)));
            return Optional.empty();
        }
        return Optional.of(key);
    }

    static boolean isReserved(@NonNull String key) {
        String normalized = normalize(key);
        return RESERVED_USAGE_KEYS.contains(normalized) || ModelPriceField.BUILT_IN_KEYS.containsKey(normalized);
    }

    // The usage parsers' own normalization (UsageKeys.normalize): camelCase and dashes to snake case, lower case, and
    // the namespaces some clients prefix every key with dropped.
    static String normalize(@NonNull String key) {
        String normalized = Arrays.stream(key.split("\\.", -1))
                .map(segment -> CAMEL_CASE_BOUNDARY.matcher(segment).replaceAll("$1_$2")
                        .replace('-', '_')
                        .toLowerCase(Locale.ROOT))
                .collect(Collectors.joining("."));
        return NAMESPACES.stream()
                .filter(namespace -> normalized.startsWith(namespace) && normalized.length() > namespace.length())
                .findFirst()
                .map(namespace -> normalized.substring(namespace.length()))
                .orElse(normalized);
    }

    // ----- under the lock

    /**
     * Every rate must name a field the save leaves, or a built-in key. A rate for a field this save removes reports
     * {@code rate_field_in_use} once per field, naming the rows; any other unknown key {@code unknown_rate_field} on
     * its row. {@code drafts} are in request order, so a draft's position is its row.
     */
    List<Problem> checkRateFields(@NonNull List<ModelPriceDraft> drafts, @NonNull List<ModelPriceField> remaining,
            @NonNull List<ModelPriceField> stored) {
        Set<String> remainingKeys = remaining.stream().map(ModelPriceField::fieldKey).collect(Collectors.toSet());
        Set<String> storedKeys = stored.stream().map(ModelPriceField::fieldKey).collect(Collectors.toSet());
        var errors = new ArrayList<Problem>();
        Map<String, List<Integer>> rowsByRemovedField = new LinkedHashMap<>();
        for (int index = 0; index < drafts.size(); index++) {
            for (CustomRate rate : drafts.get(index).price().customRates()) {
                String key = rate.fieldKey();
                if (ModelPriceField.BUILT_IN_KEYS.containsKey(key) || remainingKeys.contains(key)) {
                    continue;
                }
                if (storedKeys.contains(key)) {
                    rowsByRemovedField.computeIfAbsent(key, unused -> new ArrayList<>()).add(index);
                } else {
                    errors.add(problem(index, CUSTOM_RATES, Code.UNKNOWN_RATE_FIELD,
                            "No field reads '%s': add it to fields, or remove this rate".formatted(key)));
                }
            }
        }
        rowsByRemovedField.forEach((key, rows) -> errors.add(problem(null, FIELDS, Code.RATE_FIELD_IN_USE,
                "'%s' is still rated on rows %s: remove those rates in the same save".formatted(key,
                        describeRows(drafts, rows)))));
        return List.copyOf(errors);
    }

    /**
     * Rows store only a rate, and read rate_per, unit and part_of from the field when they price, so changing any of
     * them would silently reprice every row that rates the field. That's refused while a row of the save rates it.
     */
    List<Problem> checkRepricedFields(@NonNull List<ModelPriceDraft> drafts, @NonNull List<ModelPriceField> requested,
            @NonNull List<ModelPriceField> stored) {
        Map<String, ModelPriceField> storedByKey = stored.stream()
                .collect(Collectors.toMap(ModelPriceField::fieldKey, field -> field));
        var errors = new ArrayList<Problem>();
        for (int i = 0; i < requested.size(); i++) {
            ModelPriceField after = requested.get(i);
            ModelPriceField before = storedByKey.get(after.fieldKey());
            if (before == null) {
                continue;
            }
            List<String> changed = new ArrayList<>();
            if (before.ratePer() != after.ratePer()) {
                changed.add(RATE_PER);
            }
            if (before.unit() != after.unit()) {
                changed.add(UNIT);
            }
            if (before.partOf() != after.partOf()) {
                changed.add(PART_OF);
            }
            if (changed.isEmpty()) {
                continue;
            }
            List<Integer> rows = new ArrayList<>();
            for (int index = 0; index < drafts.size(); index++) {
                if (drafts.get(index).price().customRates().stream()
                        .anyMatch(rate -> rate.fieldKey().equals(after.fieldKey()))) {
                    rows.add(index);
                }
            }
            if (!rows.isEmpty()) {
                errors.add(problem(null, "%s[%d]".formatted(FIELDS, i), Code.RATED_FIELD_CHANGED,
                        "'%s' is rated on rows %s, so changing its %s would reprice them: remove those rates in the same save, or add a new field"
                                .formatted(after.fieldKey(), describeRows(drafts, rows),
                                        String.join(", ", changed))));
            }
        }
        return List.copyOf(errors);
    }

    // Row numbers count from 1, then the models they price.
    private String describeRows(List<ModelPriceDraft> drafts, List<Integer> rows) {
        return "%s (%s)".formatted(
                rows.stream().map(row -> String.valueOf(row + 1)).collect(Collectors.joining(", ")),
                rows.stream().map(row -> drafts.get(row).price().modelName())
                        .collect(Collectors.toCollection(TreeSet::new)).stream()
                        .collect(Collectors.joining(", ")));
    }

    // ----- helpers

    private void unknownProperties(@Nullable Integer index, String path, JsonNode node, Set<String> known,
            Set<String> readOnly, List<Problem> errors) {
        node.fieldNames().forEachRemaining(name -> {
            if (!known.contains(name) && !readOnly.contains(name)) {
                String echoed = StringUtils.abbreviate(name, CustomModelPriceValidator.MAX_ECHOED_LENGTH);
                errors.add(problem(index, path + "." + echoed, Code.UNKNOWN_FIELD,
                        "Unknown field '%s.%s'".formatted(path, echoed)));
            }
        });
    }

    private <E> Optional<E> enumValue(String path, @Nullable JsonNode value, E[] values,
            java.util.function.Function<E, String> name, Code code, List<Problem> errors) {
        Optional<String> sent = text(path, value, errors);
        if (sent.isEmpty()) {
            return Optional.empty();
        }
        String normalized = sent.get().strip().toLowerCase(Locale.ROOT);
        Optional<E> match = Arrays.stream(values).filter(candidate -> name.apply(candidate).equals(normalized))
                .findFirst();
        if (match.isEmpty()) {
            errors.add(problem(null, path, code, "%s is one of %s, got '%s'".formatted(path, valuesOf(values, name),
                    StringUtils.abbreviate(sent.get(), CustomModelPriceValidator.MAX_ECHOED_LENGTH))));
        }
        return match;
    }

    private <E> String valuesOf(E[] values, java.util.function.Function<E, String> name) {
        return Arrays.stream(values).map(name).collect(Collectors.joining(", "));
    }

    private Optional<String> text(String path, @Nullable JsonNode value, List<Problem> errors) {
        return text(null, path, value, errors);
    }

    private Optional<String> text(@Nullable Integer index, String path, @Nullable JsonNode value,
            List<Problem> errors) {
        if (value == null || value.isNull()) {
            return Optional.empty();
        }
        if (!value.isTextual()) {
            errors.add(problem(index, path, Code.NOT_A_STRING, "%s must be a string".formatted(path)));
            return Optional.empty();
        }
        return Optional.of(value.asText());
    }

    private boolean isSet(JsonNode node, String property) {
        JsonNode value = node.get(property);
        return value != null && !value.isNull();
    }

    private Problem problem(@Nullable Integer row, String field, Code code, String message) {
        return Problem.builder().row(row).field(field).code(code).message(message).build();
    }
}

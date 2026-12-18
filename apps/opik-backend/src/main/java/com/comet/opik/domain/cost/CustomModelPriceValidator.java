package com.comet.opik.domain.cost;

import com.comet.opik.domain.token_usage.BilledUsageKeys;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Builder;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import org.apache.commons.lang3.StringUtils;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Checks an organization's price rows as sent, before any is saved: every problem of every row is reported at once,
 * like a form shows each invalid field. A row keeps its model name as typed and is matched by the key
 * {@link ModelPriceTable#rowModelName} derives from it, so saving the returned rows again changes nothing. Providers
 * are saved the way span providers are looked up. Warnings flag rows that save but likely don't do what was meant.
 */
@UtilityClass
public class CustomModelPriceValidator {

    public static final int MAX_ROWS = 1_000;
    static final int MAX_NAME_LENGTH = 255;
    static final int MAX_NOTE_LENGTH = 500;
    static final int MAX_DECIMALS = 10;
    static final BigDecimal MAX_PRICE_PER_MILLION = new BigDecimal("100000");
    static final int MAX_PRICE_TEXT_LENGTH = 40;
    static final int MAX_ECHOED_LENGTH = 64;
    private static final BigDecimal OUT_OF_RANGE_FACTOR = BigDecimal.TEN;
    private static final BigDecimal FAR_FROM_SAVED_FACTOR = BigDecimal.valueOf(3);

    private static final String MODEL = "model";
    private static final String PROVIDER = "provider";
    private static final String KIND = "kind";
    private static final String NOTE = "note";
    private static final String INPUT_PRICE = "input_price";
    private static final String OUTPUT_PRICE = "output_price";
    private static final String CACHE_READ_PRICE = "cache_read_price";
    private static final String CACHE_WRITE_PRICE = "cache_write_price";
    private static final String ALIAS_OF = "alias_of";
    private static final String ALIAS_OF_MODEL = ALIAS_OF + "." + MODEL;
    private static final String ALIAS_OF_PROVIDER = ALIAS_OF + "." + PROVIDER;
    private static final List<String> PRICE_FIELDS = List.of(INPUT_PRICE, OUTPUT_PRICE, CACHE_READ_PRICE,
            CACHE_WRITE_PRICE);
    private static final Set<String> FIELDS = Set.of(MODEL, PROVIDER, KIND, INPUT_PRICE, OUTPUT_PRICE,
            CACHE_READ_PRICE, CACHE_WRITE_PRICE, ALIAS_OF, NOTE, PricedFieldChecks.CUSTOM_RATES);
    // What a listed row also carries, so rows read from the API can be sent back unchanged.
    private static final Set<String> READ_ONLY_FIELDS = Set.of("id", "created_at", "created_by", "last_updated_at",
            "last_updated_by");
    private static final Set<String> ALIAS_OF_FIELDS = Set.of(MODEL, PROVIDER);
    private static final Map<String, String> PRICE_LABELS = Map.of(INPUT_PRICE, "Input price", OUTPUT_PRICE,
            "Output price", CACHE_READ_PRICE, "Cache read price", CACHE_WRITE_PRICE, "Cache write price");

    /** The codes of errors and warnings, which the frontend and the EM tab match on. */
    public enum Code {
        TOO_MANY_ROWS,
        NOT_AN_OBJECT,
        UNKNOWN_FIELD,
        NOT_A_STRING,
        NOT_A_NUMBER,
        MISSING_MODEL,
        NAME_TOO_LONG,
        CONTROL_CHARACTERS,
        MISSING_KIND,
        UNKNOWN_KIND,
        NOTE_TOO_LONG,
        NO_PRICE,
        FIELD_NOT_FOR_KIND,
        MISSING_ALIAS_TARGET,
        TOO_MANY_DECIMALS,
        PRICE_TOO_HIGH,
        CACHE_PRICE_NOT_POSITIVE,
        NEGATIVE_PRICE,
        DUPLICATE_ROW,
        ALIAS_TARGET_IS_ITSELF,
        ALIAS_TARGET_IS_ALIAS,
        ALIAS_TARGET_UNPRICED,
        NAME_NORMALIZED,
        PROVIDER_UNPRICED,
        ALIAS_TARGET_NEEDS_PROVIDER,
        SHADOWS_BUILTIN,
        NO_BASE,
        PRICED_PER_UNIT,
        PRICE_OUT_OF_RANGE,
        FAR_FROM_SAVED,
        NOT_A_LIST,
        CUSTOM_RATES_DISABLED,
        TOO_MANY_RATES,
        TOO_MANY_FIELDS,
        DUPLICATE_FIELD,
        INVALID_FIELD_KEY,
        RESERVED_KEY,
        MISSING_LABEL,
        UNKNOWN_CATEGORY,
        UNKNOWN_UNIT,
        INVALID_RATE_PER,
        UNKNOWN_RATE_FIELD,
        RATE_NOT_POSITIVE,
        RATE_FIELD_IN_USE,
        RATED_FIELD_CHANGED,
        RATE_NEVER_BILLS;

        @JsonValue
        public String value() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    @Builder(toBuilder = true)
    public record Problem(Integer row, String field, @NonNull Code code, @NonNull String message) {
    }

    /**
     * {@code rows} holds the rows to save, and only when there are no errors. {@code fields} holds the fields to save,
     * or null when the request left the saved fields as they are.
     */
    @Builder(toBuilder = true)
    public record Result(@NonNull List<ModelPriceDraft> rows, @NonNull List<Problem> errors,
            @NonNull List<Problem> warnings, @Nullable List<ModelPriceField> fields) {

        public boolean isValid() {
            return errors.isEmpty();
        }
    }

    @Builder(toBuilder = true)
    private record ParsedRow(int index, @NonNull CustomModelPrice price, String note,
            @NonNull List<Problem> normalized, boolean customRatesOmitted) {
    }

    @Builder(toBuilder = true)
    private record RowKey(@NonNull String modelName, @NonNull String provider) {
    }

    /**
     * {@code fields} null leaves the saved fields as they are. With custom rates off, a request that sends fields or
     * sets a rate on any row is rejected; an empty {@code custom_rates} is accepted, as it is what a listed row reads
     * back as.
     */
    public Result validate(@NonNull List<JsonNode> rows, @Nullable List<JsonNode> fields,
            boolean customRatesEnabled) {
        // Nothing else is checked past the limit, so a rejected request costs the same whatever its size.
        if (rows.size() > MAX_ROWS) {
            return Result.builder()
                    .rows(List.of())
                    .errors(List.of(problem(null, null, Code.TOO_MANY_ROWS,
                            "At most %d rows can be saved, got %d".formatted(MAX_ROWS, rows.size()))))
                    .warnings(List.of())
                    .build();
        }
        var errors = new ArrayList<Problem>();
        List<ModelPriceField> parsedFields = fields == null
                ? null
                : PricedFieldChecks.parseFields(fields, customRatesEnabled, errors);
        var parsedRows = new ArrayList<ParsedRow>();
        Set<String> invalidRowNames = new HashSet<>();
        Map<RowKey, ParsedRow> firstRowByKey = new HashMap<>();
        for (int index = 0; index < rows.size(); index++) {
            Optional<ParsedRow> parsed = parse(index, rows.get(index), customRatesEnabled, invalidRowNames, errors);
            if (parsed.isEmpty()) {
                continue;
            }
            RowKey key = keyOf(parsed.get().price());
            ParsedRow first = firstRowByKey.putIfAbsent(key, parsed.get());
            if (first != null) {
                errors.add(duplicateRow(index, first, parsed.get().price().modelName(), key));
                continue;
            }
            parsedRows.add(parsed.get());
        }
        checkAliasTargets(parsedRows, invalidRowNames, errors);
        var warnings = warnings(parsedRows, errors);
        List<ModelPriceDraft> drafts = errors.isEmpty()
                ? parsedRows.stream()
                        .map(row -> ModelPriceDraft.builder()
                                .price(row.price())
                                .note(row.note())
                                .customRatesOmitted(row.customRatesOmitted())
                                .build())
                        .toList()
                : List.of();
        return Result.builder()
                .rows(drafts)
                .errors(List.copyOf(errors))
                .warnings(warnings)
                .fields(errors.isEmpty() ? parsedFields : null)
                .build();
    }

    /**
     * The checks that need the saved list, run under its lock on the rows as they will be saved, omitted rates
     * restored: every fixed row has a price or a rate, every rate names a field the save leaves, and no field a row
     * rates changes how it prices. {@code fields} null leaves the saved fields as they are. Drafts are in request
     * order, so a draft's position is its row.
     */
    public List<Problem> checkSavedRows(@NonNull List<ModelPriceDraft> drafts, @Nullable List<ModelPriceField> fields,
            @NonNull List<ModelPriceField> stored) {
        var errors = new ArrayList<Problem>();
        for (int index = 0; index < drafts.size(); index++) {
            CustomModelPrice price = drafts.get(index).price();
            if (price.kind() == CustomModelPrice.Kind.FIXED && !price.hasTokenPrices() && !price.hasCustomRates()) {
                errors.add(noPrice(index));
            }
        }
        errors.addAll(PricedFieldChecks.checkRateFields(drafts, fields == null ? stored : fields, stored));
        if (fields != null) {
            errors.addAll(PricedFieldChecks.checkRepricedFields(drafts, fields, stored));
        }
        return List.copyOf(errors);
    }

    /**
     * The rates of 0 the save would add: refused unless the row they're on already saved that field at 0. Run against
     * the saved rows, with omitted rates restored; {@code sentRows} are the rows as sent, in the drafts' order.
     */
    public List<Problem> checkNewZeroRates(@NonNull List<JsonNode> sentRows, @NonNull List<ModelPriceDraft> drafts,
            @NonNull List<ModelPriceRow> stored) {
        return PricedFieldChecks.checkNewZeroRates(sentRows, drafts, ModelPriceDiff.matches(stored, drafts));
    }

    // Catches a slipped digit the built-in check misses when the organization pays far from the built-in price.
    // Drafts are in request order, so a draft's position is its row, but their rates are sorted by key, so a rate is
    // named by its place in the row as sent.
    public List<Problem> savedPriceWarnings(@NonNull List<JsonNode> sentRows, @NonNull List<ModelPriceDraft> drafts,
            @NonNull List<ModelPriceChange> changes) {
        var warnings = new ArrayList<Problem>();
        for (ModelPriceChange change : changes) {
            CustomModelPrice before = change.before().price();
            CustomModelPrice after = change.after().price();
            int index = IntStream.range(0, drafts.size())
                    .filter(position -> isSameRow(drafts.get(position).price(), after))
                    .findFirst()
                    .orElse(-1);
            if (index < 0) {
                continue;
            }
            Stream.of(
                    farFromSaved(index, INPUT_PRICE, before.inputPerMillion(), after.inputPerMillion()),
                    farFromSaved(index, OUTPUT_PRICE, before.outputPerMillion(), after.outputPerMillion()),
                    farFromSaved(index, CACHE_READ_PRICE, before.cacheReadPerMillion(),
                            after.cacheReadPerMillion()),
                    farFromSaved(index, CACHE_WRITE_PRICE, before.cacheWritePerMillion(),
                            after.cacheWritePerMillion()))
                    .flatMap(Optional::stream)
                    .forEach(warnings::add);
            warnings.addAll(farFromSavedRates(index, sentRows.get(index), before, after));
        }
        return List.copyOf(warnings);
    }

    private boolean isSameRow(CustomModelPrice draft, CustomModelPrice changed) {
        return draft.modelName().equals(changed.modelName()) && draft.provider().equals(changed.provider());
    }

    private List<Problem> farFromSavedRates(int index, JsonNode sentRow, CustomModelPrice before,
            CustomModelPrice after) {
        JsonNode sentRates = sentRow.get(PricedFieldChecks.CUSTOM_RATES);
        if (sentRates == null || !sentRates.isArray()) {
            return List.of();
        }
        Map<String, BigDecimal> saved = PricedFieldChecks.ratesByKey(before);
        Map<String, BigDecimal> updated = PricedFieldChecks.ratesByKey(after);
        var warnings = new ArrayList<Problem>();
        for (int i = 0; i < sentRates.size(); i++) {
            String key = PricedFieldChecks.keyOf(sentRates.get(i).path(PricedFieldChecks.FIELD_KEY).asText(""));
            BigDecimal rate = updated.get(key);
            if (isFarFrom(rate, saved.get(key))) {
                warnings.add(problem(index, "%s[%d].rate".formatted(PricedFieldChecks.CUSTOM_RATES, i),
                        Code.FAR_FROM_SAVED, "The %s rate changed from %s to %s, %s the saved rate".formatted(key,
                                plain(saved.get(key)), plain(rate), describeFarFrom(rate, saved.get(key)))));
            }
        }
        return warnings;
    }

    private Optional<Problem> farFromSaved(int index, String field, @Nullable BigDecimal saved,
            @Nullable BigDecimal perMillion) {
        if (!isFarFrom(perMillion, saved)) {
            return Optional.empty();
        }
        return Optional.of(problem(index, field, Code.FAR_FROM_SAVED,
                "%s changed from %s to %s per 1M tokens, %s the saved price".formatted(PRICE_LABELS.get(field),
                        plain(saved), plain(perMillion), describeFarFrom(perMillion, saved))));
    }

    private boolean isFarFrom(@Nullable BigDecimal value, @Nullable BigDecimal saved) {
        if (value == null || saved == null || value.signum() <= 0 || saved.signum() <= 0) {
            return false;
        }
        return value.compareTo(saved.multiply(FAR_FROM_SAVED_FACTOR)) > 0
                || value.multiply(FAR_FROM_SAVED_FACTOR).compareTo(saved) < 0;
    }

    private String describeFarFrom(BigDecimal value, BigDecimal saved) {
        return value.compareTo(saved) > 0 ? "over 3 times" : "under a third of";
    }

    private String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private Problem duplicateRow(int index, ParsedRow first, String modelName, RowKey key) {
        String clashReason = first.price().modelName().equals(modelName)
                ? ""
                : "; both match spans whose model, without the part before its first '/', is '%s'"
                        .formatted(key.modelName());
        return problem(index, MODEL, Code.DUPLICATE_ROW, "Row %d already prices '%s' on %s%s".formatted(
                first.index() + 1, first.price().modelName(), describeProvider(key.provider()), clashReason));
    }

    private Optional<ParsedRow> parse(int index, JsonNode node, boolean customRatesEnabled,
            Set<String> invalidRowNames, List<Problem> errors) {
        if (node == null || !node.isObject()) {
            errors.add(problem(index, null, Code.NOT_AN_OBJECT, "Each row must be a JSON object"));
            return Optional.empty();
        }
        int errorsBefore = errors.size();
        node.fieldNames().forEachRemaining(field -> {
            if (!FIELDS.contains(field) && !READ_ONLY_FIELDS.contains(field)) {
                errors.add(problem(index, echoed(field), Code.UNKNOWN_FIELD,
                        "Unknown field '%s'".formatted(echoed(field))));
            }
        });

        Optional<String> sentModel = text(index, node, MODEL, MODEL, errors);
        Optional<String> model = sentModel.flatMap(sent -> name(index, MODEL, sent, errors));
        String lookupName = model.map(ModelPriceTable::rowModelName).orElse("");
        if (!isSet(node, MODEL) || model.filter(String::isEmpty).isPresent()) {
            errors.add(problem(index, MODEL, Code.MISSING_MODEL, "Every row needs a model"));
        } else if (model.isPresent() && lookupName.isEmpty()) {
            errors.add(problem(index, MODEL, Code.MISSING_MODEL, "The model has no name after its provider"));
        }
        Optional<String> sentProvider = text(index, node, PROVIDER, PROVIDER, errors);
        Optional<String> provider = sentProvider.flatMap(sent -> name(index, PROVIDER, sent, errors));
        String rowProvider = rowProvider(provider, model);

        Optional<CustomModelPrice.Kind> kind = kind(index, node, errors);
        Map<String, BigDecimal> prices = new HashMap<>();
        price(index, node, INPUT_PRICE, false, errors).ifPresent(price -> prices.put(INPUT_PRICE, price));
        boolean freeInput = prices.containsKey(INPUT_PRICE) && prices.get(INPUT_PRICE).signum() == 0;
        PRICE_FIELDS.stream()
                .filter(field -> !INPUT_PRICE.equals(field))
                .forEach(field -> price(index, node, field, freeInput, errors)
                        .ifPresent(price -> prices.put(field, price)));
        PricedFieldChecks.ParsedRates rates = PricedFieldChecks.parseRates(index, node, customRatesEnabled, errors);
        Optional<String> note = text(index, node, NOTE, NOTE, errors);
        note.filter(text -> text.length() > MAX_NOTE_LENGTH).ifPresent(text -> errors.add(problem(index, NOTE,
                Code.NOTE_TOO_LONG, "The note is %d characters, at most %d".formatted(text.length(),
                        MAX_NOTE_LENGTH))));

        var priceBuilder = CustomModelPrice.builder()
                .modelName(model.orElse(""))
                .provider(rowProvider)
                .kind(kind.orElse(CustomModelPrice.Kind.FIXED))
                .inputPerMillion(prices.get(INPUT_PRICE))
                .outputPerMillion(prices.get(OUTPUT_PRICE))
                .cacheReadPerMillion(prices.get(CACHE_READ_PRICE))
                .cacheWritePerMillion(prices.get(CACHE_WRITE_PRICE))
                .customRates(rates.rates());
        var normalized = new ArrayList<Problem>();
        model.flatMap(saved -> nameNotice(index, MODEL, sentModel, saved)).ifPresent(normalized::add);
        providerNotice(index, PROVIDER, sentProvider, rowProvider).ifPresent(normalized::add);
        kind.ifPresent(rowKind -> {
            if (rowKind == CustomModelPrice.Kind.FIXED) {
                checkFixed(index, node, sendsRates(node) || rates.omitted(), errors);
            } else {
                checkAlias(index, node, priceBuilder, normalized, errors);
            }
        });
        if (errors.size() != errorsBefore) {
            if (!lookupName.isEmpty()) {
                invalidRowNames.add(lookupName);
            }
            return Optional.empty();
        }
        return Optional.of(ParsedRow.builder()
                .index(index)
                .price(priceBuilder.build())
                .note(note.orElse(null))
                .normalized(List.copyOf(normalized))
                .customRatesOmitted(rates.omitted())
                .build());
    }

    // A blank provider comes from the model's prefix, the way a span with that name and no provider is looked up:
    // "bifrost/gpt-4o" is filed under bifrost, so it doesn't reprice every provider's gpt-4o.
    private String rowProvider(Optional<String> provider, Optional<String> model) {
        return ProviderRegistry.resolve(provider.orElse(null), model.orElse(null))
                .orElse(CustomModelPrice.ANY_PROVIDER);
    }

    // Whether the row sends any rate, valid or not: a row whose rates were rejected isn't also missing a price.
    private boolean sendsRates(JsonNode node) {
        JsonNode customRates = node.get(PricedFieldChecks.CUSTOM_RATES);
        return customRates != null && customRates.isArray() && !customRates.isEmpty();
    }

    // A row sent without its rates keeps the saved ones, which only checkSavedRows sees, so it's checked there.
    private void checkFixed(int index, JsonNode node, boolean mayHaveRates, List<Problem> errors) {
        if (isSet(node, ALIAS_OF)) {
            errors.add(problem(index, ALIAS_OF, Code.FIELD_NOT_FOR_KIND, "A fixed row can't have alias_of"));
        }
        if (!mayHaveRates && PRICE_FIELDS.stream().noneMatch(field -> isSet(node, field))) {
            errors.add(noPrice(index));
        }
    }

    private Problem noPrice(int index) {
        return problem(index, null, Code.NO_PRICE, "A fixed row needs at least one price or custom rate");
    }

    // The target keeps its vendor prefix: a gateway model such as openai/gpt-4o-mini on openrouter is priced as the
    // gateway files it, or through its origin provider, which the resolver finds from that prefix.
    private void checkAlias(int index, JsonNode node, CustomModelPrice.CustomModelPriceBuilder priceBuilder,
            List<Problem> normalized, List<Problem> errors) {
        PRICE_FIELDS.stream().filter(field -> isSet(node, field)).forEach(field -> errors.add(problem(index, field,
                Code.FIELD_NOT_FOR_KIND, "An alias row prices like its target, so it can't have %s".formatted(field))));
        JsonNode customRates = node.get(PricedFieldChecks.CUSTOM_RATES);
        if (customRates != null && customRates.isArray() && !customRates.isEmpty()) {
            errors.add(problem(index, PricedFieldChecks.CUSTOM_RATES, Code.FIELD_NOT_FOR_KIND,
                    "An alias row prices like its target, so it can't have custom_rates"));
        }
        JsonNode aliasOf = node.get(ALIAS_OF);
        if (aliasOf == null || !aliasOf.isObject()) {
            errors.add(problem(index, ALIAS_OF, Code.MISSING_ALIAS_TARGET,
                    "An alias row needs alias_of with the model it prices like"));
            return;
        }
        aliasOf.fieldNames().forEachRemaining(field -> {
            if (!ALIAS_OF_FIELDS.contains(field)) {
                errors.add(problem(index, ALIAS_OF + "." + echoed(field), Code.UNKNOWN_FIELD,
                        "Unknown field '%s.%s'".formatted(ALIAS_OF, echoed(field))));
            }
        });
        Optional<String> sentTarget = text(index, aliasOf, MODEL, ALIAS_OF_MODEL, errors);
        Optional<String> target = sentTarget.flatMap(sent -> name(index, ALIAS_OF_MODEL, sent, errors));
        Optional<String> sentTargetProvider = text(index, aliasOf, PROVIDER, ALIAS_OF_PROVIDER, errors);
        Optional<String> targetProvider = sentTargetProvider
                .flatMap(sent -> name(index, ALIAS_OF_PROVIDER, sent, errors));
        if (!isSet(aliasOf, MODEL) || target.map(ModelPriceTable::rowModelName).filter(String::isEmpty).isPresent()) {
            errors.add(problem(index, ALIAS_OF_MODEL, Code.MISSING_ALIAS_TARGET,
                    "An alias row needs the model it prices like"));
            return;
        }
        if (target.isEmpty()) {
            return;
        }
        String aliasProvider = ProviderRegistry.resolve(targetProvider.orElse(null), target.get())
                .orElse(CustomModelPrice.SPAN_PROVIDER);
        priceBuilder.aliasModelName(target.get()).aliasProvider(aliasProvider);
        nameNotice(index, ALIAS_OF_MODEL, sentTarget, target.get()).ifPresent(normalized::add);
        providerNotice(index, ALIAS_OF_PROVIDER, sentTargetProvider, aliasProvider).ifPresent(normalized::add);
    }

    // Only when the saved name differs from the sent one: clients read name_normalized as "use the saved form
    // instead", so a note on a name kept as typed would have them retype it.
    private Optional<Problem> nameNotice(int index, String field, Optional<String> sent, String saved) {
        if (sent.orElse("").equals(saved)) {
            return Optional.empty();
        }
        return Optional.of(problem(index, field, Code.NAME_NORMALIZED,
                "Saved as '%s', without the spaces or invisible characters at its ends".formatted(saved)));
    }

    private Optional<Problem> providerNotice(int index, String field, Optional<String> sent, String saved) {
        if (sent.orElse("").equals(saved)) {
            return Optional.empty();
        }
        String savedAs = switch (field) {
            case PROVIDER -> describeProvider(saved);
            default -> saved.isEmpty() ? "the span's own provider" : "'%s'".formatted(saved);
        };
        return Optional.of(problem(index, field, Code.NAME_NORMALIZED,
                "Saved as %s, the form spans are looked up in".formatted(savedAs)));
    }

    private void checkAliasTargets(List<ParsedRow> rows, Set<String> invalidRowNames, List<Problem> errors) {
        var targets = new AliasTargets(rows.stream().map(ParsedRow::price).toList());
        for (ParsedRow row : rows) {
            if (row.price().kind() == CustomModelPrice.Kind.ALIAS) {
                aliasTargetProblem(row, targets, invalidRowNames).ifPresent(errors::add);
            }
        }
    }

    // A target that names no provider is looked up under the span's own provider: the row's, or each span's for an
    // any-provider row, which is then empty.
    private String targetProviderOf(CustomModelPrice alias) {
        return CustomModelPrice.SPAN_PROVIDER.equals(alias.aliasProvider()) ? alias.provider() : alias.aliasProvider();
    }

    private Optional<Problem> aliasTargetProblem(ParsedRow row, AliasTargets targets, Set<String> invalidRowNames) {
        CustomModelPrice alias = row.price();
        String targetProvider = targetProviderOf(alias);
        String targetName = ModelPriceTable.rowModelName(alias.aliasModelName());
        if (keyOf(alias).equals(RowKey.builder().modelName(targetName).provider(targetProvider).build())) {
            return Optional.of(problem(row.index(), ALIAS_OF, Code.ALIAS_TARGET_IS_ITSELF,
                    "An alias row can't price like itself"));
        }
        // Whether the target prices depends on a row that has errors of its own, which the user fixes first.
        if (invalidRowNames.contains(targetName)) {
            return Optional.empty();
        }
        boolean underEveryProvider = targetProvider.isEmpty();
        // The target is priced with alias rows skipped, so if a span named like the target would match another alias,
        // the two bill differently. Spans match any spelling (a date suffix stripped, ...), not only the exact name.
        // Matching this row itself is fine: both then end at the target's own price.
        Optional<CustomModelPrice> targetAlias = targets.firstRows(alias.aliasModelName(), targetProvider,
                underEveryProvider).stream()
                .filter(target -> target.kind() == CustomModelPrice.Kind.ALIAS && !target.equals(alias))
                .findFirst();
        if (targetAlias.isPresent()) {
            return Optional.of(problem(row.index(), ALIAS_OF, Code.ALIAS_TARGET_IS_ALIAS,
                    "'%s' is an alias too: point this row at a model with a price"
                            .formatted(targetAlias.get().modelName())));
        }
        if (!targets.priced(alias.aliasModelName(), targetProvider, underEveryProvider)) {
            return Optional.of(problem(row.index(), ALIAS_OF, Code.ALIAS_TARGET_UNPRICED,
                    "Neither the built-in prices nor these rows price '%s' on %s".formatted(alias.aliasModelName(),
                            describeProvider(targetProvider))));
        }
        return Optional.empty();
    }

    private List<Problem> warnings(List<ParsedRow> rows, List<Problem> errors) {
        var warnings = new ArrayList<Problem>();
        Set<Integer> rowsWithErrors = errors.stream()
                .map(Problem::row)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        PriceLayers layers = PriceLayers.of("validation", 0, rows.stream().map(ParsedRow::price).toList());
        for (ParsedRow row : rows) {
            CustomModelPrice price = row.price();
            warnings.addAll(row.normalized());
            if (!price.provider().isEmpty() && !ModelPriceTable.isPricedProvider(price.provider())) {
                warnings.add(problem(row.index(), PROVIDER, Code.PROVIDER_UNPRICED,
                        "No built-in price is filed under '%s', so only these rows price its spans"
                                .formatted(price.provider())));
            }
            List<ModelPrice> bases = builtInBases(price);
            if (price.kind() == CustomModelPrice.Kind.ALIAS) {
                warnings.addAll(aliasRowWarnings(row.index(), price, bases));
                if (!rowsWithErrors.contains(row.index())) {
                    aliasTargetProviderWarning(row.index(), price, layers).ifPresent(warnings::add);
                }
            } else {
                warnings.addAll(fixedRowWarnings(row.index(), price, bases));
                warnings.addAll(unreportedSliceWarnings(row.index(), price));
            }
        }
        return List.copyOf(warnings);
    }

    // A rate on audio or reasoning tokens bills only where the provider's usage reports those tokens on their own.
    private List<Problem> unreportedSliceWarnings(int index, CustomModelPrice price) {
        if (price.provider().isEmpty()) {
            return List.of();
        }
        return price.customRates().stream()
                .map(CustomRate::fieldKey)
                .filter(ModelPriceField::splitsTokens)
                .filter(key -> !BilledUsageKeys.reportsSlice(price.provider(), key))
                .map(key -> problem(index, PricedFieldChecks.CUSTOM_RATES, Code.RATE_NEVER_BILLS,
                        "%s usage doesn't report %s on their own, so this rate bills nothing".formatted(
                                describeProvider(price.provider()),
                                ModelPriceField.builtIn(key).map(BuiltInPricedField::label).orElse(key)
                                        .toLowerCase(Locale.ROOT))))
                .toList();
    }

    // An any-provider alias without a target provider prices spans with no provider, or on one that doesn't price the
    // target, only through the single provider pricing the target under its exact name, as the resolver does.
    private Optional<Problem> aliasTargetProviderWarning(int index, CustomModelPrice alias, PriceLayers layers) {
        if (!alias.provider().isEmpty() || !CustomModelPrice.SPAN_PROVIDER.equals(alias.aliasProvider())) {
            return Optional.empty();
        }
        boolean pricesSpansWithoutProvider = ModelPriceResolver.resolve(alias.modelName(), null, layers)
                .map(ModelPriceResolver.PriceMatch::customRow)
                .filter(alias::equals)
                .isPresent();
        if (pricesSpansWithoutProvider) {
            return Optional.empty();
        }
        return Optional.of(problem(index, ALIAS_OF_PROVIDER, Code.ALIAS_TARGET_NEEDS_PROVIDER,
                ("Spans with no provider, or on one that doesn't price '%s', get no price from this alias, as no single"
                        + " provider prices it under that name. Pick the provider to price it like")
                        .formatted(alias.aliasModelName())));
    }

    // Spans of a model priced per unit keep their built-in price when the alias target is priced per token, as token
    // rates would bill them for tokens they never log.
    private List<Problem> aliasRowWarnings(int index, CustomModelPrice alias, List<ModelPrice> bases) {
        if (bases.isEmpty()) {
            return List.of();
        }
        if (bases.stream().anyMatch(ModelPrice::isPricedPerUnit) && !isTargetPricedPerUnit(alias)) {
            return List.of(problem(index, MODEL, Code.PRICED_PER_UNIT,
                    "'%s' is priced per second or per character, so the token prices of '%s' don't apply"
                            .formatted(alias.modelName(), alias.aliasModelName())));
        }
        return List.of(problem(index, MODEL, Code.SHADOWS_BUILTIN,
                "'%s' has a built-in price, which this alias replaces".formatted(alias.modelName())));
    }

    // Only a built-in price is billed per unit, as a fixed row sets token rates, so this request's rows don't matter.
    private boolean isTargetPricedPerUnit(CustomModelPrice alias) {
        String targetProvider = targetProviderOf(alias);
        if (targetProvider.isEmpty()) {
            return ModelPriceResolver.builtInMatchesUnderEveryProvider(alias.aliasModelName()).stream()
                    .anyMatch(match -> match.price().isPricedPerUnit());
        }
        return ModelPriceResolver.resolve(alias.aliasModelName(), targetProvider)
                .filter(match -> match.price().isPricedPerUnit())
                .isPresent();
    }

    // The built-in prices the row's spans would get without it. The typed name is looked up as a span with that name
    // is, never the lookup key, which would lose one more segment. A span can also carry a vendor prefix the row's
    // name lacks: a span named openai/gpt-4o-mini on OpenRouter finds a built-in price through it, so each spelling
    // such a span could have is looked up. An any-provider row applies under every provider that prices the model.
    private List<ModelPrice> builtInBases(CustomModelPrice price) {
        if (price.provider().isEmpty()) {
            return ModelPriceResolver.builtInMatchesUnderEveryProvider(price.modelName()).stream()
                    .map(ModelPriceResolver.PriceMatch::price)
                    .distinct()
                    .toList();
        }
        return Stream.concat(Stream.of(price.modelName()), ModelPriceTable.prefixedModelNames(
                ModelPriceTable.rowModelName(price.modelName()), price.provider()).stream())
                .map(name -> ModelPriceResolver.resolve(name, price.provider()))
                .flatMap(Optional::stream)
                .map(ModelPriceResolver.PriceMatch::price)
                .findFirst()
                .stream()
                .toList();
    }

    // Token prices, or a rate on audio or reasoning tokens: none of them apply on a model priced per unit.
    private boolean hasTokenPrice(CustomModelPrice price) {
        return Stream.of(price.inputPerMillion(), price.outputPerMillion(), price.cacheReadPerMillion(),
                price.cacheWritePerMillion()).anyMatch(Objects::nonNull)
                || price.customRates().stream()
                        .anyMatch(rate -> ModelPriceField.splitsTokens(rate.fieldKey()));
    }

    private List<Problem> fixedRowWarnings(int index, CustomModelPrice price, List<ModelPrice> bases) {
        if (bases.isEmpty()) {
            return List.of(problem(index, MODEL, Code.NO_BASE,
                    "No built-in price for '%s' on %s: rates left unset bill nothing, and cached tokens bill at the input price"
                            .formatted(price.modelName(), describeProvider(price.provider()))));
        }
        if (bases.stream().anyMatch(ModelPrice::isPricedPerUnit)) {
            // A row that only sets custom rates is how a per-unit model is repriced, so it gets no warning.
            if (!hasTokenPrice(price)) {
                return List.of();
            }
            return List.of(problem(index, MODEL, Code.PRICED_PER_UNIT,
                    "'%s' is priced per second or per character, so token prices don't apply"
                            .formatted(price.modelName())));
        }
        return Stream.of(
                outOfRange(index, INPUT_PRICE, price.inputPerMillion(), bases, ModelPrice::inputPrice),
                outOfRange(index, OUTPUT_PRICE, price.outputPerMillion(), bases, ModelPrice::outputPrice),
                outOfRange(index, CACHE_READ_PRICE, price.cacheReadPerMillion(), bases,
                        ModelPrice::cacheReadInputTokenPrice),
                outOfRange(index, CACHE_WRITE_PRICE, price.cacheWritePerMillion(), bases,
                        ModelPrice::cacheCreationInputTokenPrice))
                .flatMap(Optional::stream)
                .toList();
    }

    // Over 10x or under a tenth of every built-in price the row's spans would otherwise get, which catches a per-token
    // price typed where per 1M is meant. The message names the nearest of them.
    private Optional<Problem> outOfRange(int index, String field, BigDecimal perMillion, List<ModelPrice> bases,
            Function<ModelPrice, BigDecimal> builtInPerToken) {
        if (perMillion == null || perMillion.signum() <= 0) {
            return Optional.empty();
        }
        List<BigDecimal> builtInsPerMillion = bases.stream()
                .map(builtInPerToken)
                .filter(builtIn -> builtIn.signum() > 0)
                .map(builtIn -> builtIn.movePointRight(6))
                .toList();
        if (builtInsPerMillion.isEmpty() || builtInsPerMillion.stream().anyMatch(builtIn -> inRange(perMillion,
                builtIn))) {
            return Optional.empty();
        }
        BigDecimal nearest = builtInsPerMillion.stream()
                .min(Comparator.comparingDouble(builtIn -> Math.abs(Math.log(perMillion.doubleValue())
                        - Math.log(builtIn.doubleValue()))))
                .orElseThrow();
        return Optional.of(problem(index, field, Code.PRICE_OUT_OF_RANGE,
                "%s per 1M tokens is far from the built-in %s: prices are per 1M tokens, not per token"
                        .formatted(perMillion.stripTrailingZeros().toPlainString(),
                                nearest.stripTrailingZeros().toPlainString())));
    }

    private boolean inRange(BigDecimal perMillion, BigDecimal builtInPerMillion) {
        return perMillion.compareTo(builtInPerMillion.multiply(OUT_OF_RANGE_FACTOR)) <= 0
                && perMillion.multiply(OUT_OF_RANGE_FACTOR).compareTo(builtInPerMillion) >= 0;
    }

    private Optional<CustomModelPrice.Kind> kind(int index, JsonNode node, List<Problem> errors) {
        if (!isSet(node, KIND)) {
            errors.add(problem(index, KIND, Code.MISSING_KIND, "Every row needs a kind: fixed or alias"));
            return Optional.empty();
        }
        return text(index, node, KIND, KIND, errors).flatMap(kind -> switch (kind.trim().toLowerCase(Locale.ROOT)) {
            case "fixed" -> Optional.of(CustomModelPrice.Kind.FIXED);
            case "alias" -> Optional.of(CustomModelPrice.Kind.ALIAS);
            case "" -> {
                errors.add(problem(index, KIND, Code.MISSING_KIND, "Every row needs a kind: fixed or alias"));
                yield Optional.empty();
            }
            default -> {
                errors.add(problem(index, KIND, Code.UNKNOWN_KIND,
                        "The kind is fixed or alias, got '%s'".formatted(echoed(kind))));
                yield Optional.empty();
            }
        });
    }

    private Optional<BigDecimal> price(int index, JsonNode node, String field, boolean freeInput,
            List<Problem> errors) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return Optional.empty();
        }
        BigDecimal price;
        try {
            if (value.isNumber()) {
                price = value.decimalValue();
            } else if (value.isTextual()) {
                String text = value.asText().trim();
                // BigDecimal parsing time grows faster than the text's length, and a valid price is far shorter.
                if (text.length() > MAX_PRICE_TEXT_LENGTH) {
                    throw new NumberFormatException();
                }
                price = new BigDecimal(text);
            } else {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException exception) {
            errors.add(problem(index, field, Code.NOT_A_NUMBER, "%s must be a number".formatted(field)));
            return Optional.empty();
        }
        int errorsBefore = errors.size();
        if (price.stripTrailingZeros().scale() > MAX_DECIMALS) {
            errors.add(problem(index, field, Code.TOO_MANY_DECIMALS,
                    "%s has more than %d decimals".formatted(field, MAX_DECIMALS)));
        }
        if (price.compareTo(MAX_PRICE_PER_MILLION) > 0) {
            errors.add(problem(index, field, Code.PRICE_TOO_HIGH,
                    "%s is over %s per 1M tokens".formatted(field, MAX_PRICE_PER_MILLION.toPlainString())));
        }
        boolean cachePrice = CACHE_READ_PRICE.equals(field) || CACHE_WRITE_PRICE.equals(field);
        // The calculator bills cached tokens at the input price when the cache price isn't above 0, so 0 means free
        // only with a free input, where it bills the same as leaving the field out. With any other input, leave the
        // field out to inherit the built-in cache price.
        if (cachePrice && !freeInput && price.signum() <= 0) {
            errors.add(problem(index, field, Code.CACHE_PRICE_NOT_POSITIVE,
                    "%s must be above 0; leave it out to keep the built-in cache price".formatted(field)));
        } else if (price.signum() < 0) {
            errors.add(problem(index, field, Code.NEGATIVE_PRICE, "%s can't be negative".formatted(field)));
        }
        return errors.size() == errorsBefore ? Optional.of(price) : Optional.empty();
    }

    private Optional<String> text(int index, JsonNode node, String key, String field, List<Problem> errors) {
        JsonNode value = node.get(key);
        if (value == null || value.isNull()) {
            return Optional.empty();
        }
        if (!value.isTextual()) {
            errors.add(problem(index, field, Code.NOT_A_STRING, "%s must be a string".formatted(field)));
            return Optional.empty();
        }
        return Optional.of(value.asText());
    }

    // Whitespace, control and invisible characters at either end, as a pasted value often has, are stripped and
    // reported by the name_normalized warning. Inside a name they are an error: no span name could match it.
    // String.trim() alone would keep a non-breaking space or a byte order mark.
    private Optional<String> name(int index, String field, String sent, List<Problem> errors) {
        String stripped = stripInvisible(sent);
        if (stripped.length() > MAX_NAME_LENGTH) {
            errors.add(problem(index, field, Code.NAME_TOO_LONG,
                    "%s is %d characters, at most %d".formatted(field, stripped.length(), MAX_NAME_LENGTH)));
            return Optional.empty();
        }
        // Providers are saved lower-cased, which can make them longer: 'İ' lower-cases to two characters.
        int savedLength = stripped.toLowerCase(Locale.ROOT).length();
        if (isProvider(field) && savedLength > MAX_NAME_LENGTH) {
            errors.add(problem(index, field, Code.NAME_TOO_LONG, "%s is %d characters once lower-cased, at most %d"
                    .formatted(field, savedLength, MAX_NAME_LENGTH)));
            return Optional.empty();
        }
        if (stripped.codePoints().anyMatch(CustomModelPriceValidator::isControlOrFormat)) {
            errors.add(problem(index, field, Code.CONTROL_CHARACTERS,
                    "%s can't contain control or invisible characters".formatted(field)));
            return Optional.empty();
        }
        return Optional.of(stripped);
    }

    private String stripInvisible(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isInvisible(value.codePointAt(start))) {
            start += Character.charCount(value.codePointAt(start));
        }
        while (end > start && isInvisible(value.codePointBefore(end))) {
            end -= Character.charCount(value.codePointBefore(end));
        }
        return value.substring(start, end);
    }

    private boolean isInvisible(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint) || isControlOrFormat(codePoint);
    }

    private boolean isControlOrFormat(int codePoint) {
        return Character.isISOControl(codePoint) || Character.getType(codePoint) == Character.FORMAT;
    }

    private boolean isProvider(String field) {
        return PROVIDER.equals(field) || ALIAS_OF_PROVIDER.equals(field);
    }

    private boolean isSet(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && !value.isNull();
    }

    private RowKey keyOf(CustomModelPrice price) {
        return RowKey.builder()
                .modelName(ModelPriceTable.rowModelName(price.modelName()))
                .provider(price.provider())
                .build();
    }

    private String describeProvider(String provider) {
        return provider.isEmpty() ? "any provider" : "'%s'".formatted(provider);
    }

    private String echoed(String sent) {
        return StringUtils.abbreviate(sent, MAX_ECHOED_LENGTH);
    }

    private Problem problem(Integer row, String field, Code code, String message) {
        return Problem.builder().row(row).field(field).code(code).message(message).build();
    }

    /**
     * Answers which rows and prices an alias target reaches, cached per target for one validate call: many aliases
     * share a target, and an any-provider alias whose target names no provider is checked under every provider a span
     * can have, which is every provider in the price file and every provider these rows name.
     */
    private static final class AliasTargets {

        private final PriceLayers rows;
        private final PriceLayers fixedRows;
        // The lookup orders under which a span's first match can differ: those reaching a provider some row is filed
        // under, and the empty order for every provider that reaches none, where only any-provider rows match.
        private final List<List<String>> everyProvidersLookupOrders;
        private final Map<List<Object>, List<CustomModelPrice>> firstRows = new HashMap<>();
        private final Map<List<Object>, Boolean> priced = new HashMap<>();

        AliasTargets(List<CustomModelPrice> prices) {
            List<CustomModelPrice> fixedPrices = prices.stream()
                    .filter(price -> price.kind() == CustomModelPrice.Kind.FIXED)
                    .toList();
            this.rows = PriceLayers.of("validation", 0, prices);
            this.fixedRows = PriceLayers.of("validation", 0, fixedPrices);
            Set<String> rowProviders = prices.stream()
                    .map(CustomModelPrice::provider)
                    .filter(provider -> !provider.isEmpty())
                    .collect(Collectors.toSet());
            // Spans can also come from the providers of this request's rows, which may have no built-in prices.
            Set<List<String>> lookupOrders = Stream.concat(ModelPriceTable.pricedProviders().stream(),
                    rowProviders.stream())
                    .map(ProviderRegistry::priceLookupOrder)
                    .collect(Collectors.toSet());
            this.everyProvidersLookupOrders = Stream.concat(
                    lookupOrders.stream().filter(order -> order.stream().anyMatch(rowProviders::contains)),
                    lookupOrders.stream().anyMatch(order -> order.stream().noneMatch(rowProviders::contains))
                            ? Stream.of(List.<String>of())
                            : Stream.<List<String>>empty())
                    .toList();
        }

        List<CustomModelPrice> firstRows(String target, String provider, boolean underEveryProvider) {
            return firstRows.computeIfAbsent(List.of(target, provider, underEveryProvider), unused -> underEveryProvider
                    ? ModelPriceResolver.firstCustomRows(target, everyProvidersLookupOrders, rows)
                    : ModelPriceResolver.matchingCustomRow(target, provider, rows).stream().toList());
        }

        boolean priced(String target, String provider, boolean underEveryProvider) {
            return priced.computeIfAbsent(List.of(target, provider, underEveryProvider), unused -> underEveryProvider
                    ? !ModelPriceResolver.builtInMatchesUnderEveryProvider(target).isEmpty()
                            || !ModelPriceResolver.firstCustomRows(target, everyProvidersLookupOrders, fixedRows)
                                    .isEmpty()
                    : ModelPriceResolver.resolve(target, provider, fixedRows).isPresent());
        }
    }
}

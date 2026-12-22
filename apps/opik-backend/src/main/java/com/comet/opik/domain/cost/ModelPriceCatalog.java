package com.comet.opik.domain.cost;

import com.comet.opik.api.modelprice.CustomModelPriceCatalog;
import com.comet.opik.api.modelprice.CustomModelPriceCatalogEntry;
import com.comet.opik.api.modelprice.CustomModelPriceCatalogType;
import com.comet.opik.api.modelprice.CustomModelPriceList;
import com.comet.opik.api.modelprice.CustomModelPriceRates;
import com.comet.opik.api.modelprice.CustomModelPriceRow;
import com.comet.opik.api.modelprice.CustomModelPriceRowRef;
import com.comet.opik.domain.cost.ModelPriceResolver.PriceMatch;
import lombok.Builder;
import lombok.NonNull;
import lombok.experimental.UtilityClass;

import javax.annotation.Nullable;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

@UtilityClass
public class ModelPriceCatalog {

    private static final Comparator<BuiltInModelPrice> BY_PROVIDER_THEN_MODEL = Comparator
            .comparing(BuiltInModelPrice::provider, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(BuiltInModelPrice::modelName, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(BuiltInModelPrice::modelName);

    // LiteLLM files a few models twice under names that differ only in case (together_ai/thinkingmachines/Inkling and
    // .../inkling). An organization's row matches a name in any case, and the pages key a model by its name in lower
    // case, so the first of them stands for both.
    private static final List<Default> DEFAULTS = ModelPriceTable.builtInPrices().stream()
            .filter(builtIn -> isPricedPerToken(builtIn.price()))
            .sorted(BY_PROVIDER_THEN_MODEL)
            .collect(Collectors.toMap(ModelPriceCatalog::caseInsensitiveName, Function.identity(),
                    (first, second) -> first, LinkedHashMap::new))
            .values().stream()
            .map(builtIn -> Default.builder().builtIn(builtIn).entry(defaultEntry(builtIn)).build())
            .toList();

    // Spans of a built-in model reach an organization row through any spelling of the model's name, a dated model
    // through its date-stripped name for one, so each spelling lists the defaults whose spans it can carry.
    private static final Map<String, List<BuiltInModelPrice>> DEFAULTS_BY_SPELLING = DEFAULTS.stream()
            .map(Default::builtIn)
            .flatMap(builtIn -> ModelPriceResolver.spellingsOf(builtIn.modelName()).stream()
                    .map(spelling -> Map.entry(spelling.toLowerCase(Locale.ROOT), builtIn)))
            .collect(Collectors.groupingBy(Map.Entry::getKey,
                    Collectors.mapping(Map.Entry::getValue, Collectors.toList())));

    private static final CustomModelPriceCatalog WITHOUT_ORGANIZATION = CustomModelPriceCatalog.builder()
            .version(0)
            .entries(DEFAULTS.stream().map(Default::entry).toList())
            .build();

    @Builder(toBuilder = true)
    private record Default(@NonNull BuiltInModelPrice builtIn, @NonNull CustomModelPriceCatalogEntry entry) {
    }

    @Builder(toBuilder = true)
    private record RowEntry(@NonNull CustomModelPriceCatalogEntry entry, @NonNull List<BuiltInModelPrice> replaces) {
    }

    private List<String> caseInsensitiveName(BuiltInModelPrice builtIn) {
        return List.of(builtIn.provider().toLowerCase(Locale.ROOT), builtIn.modelName().toLowerCase(Locale.ROOT));
    }

    public CustomModelPriceCatalog withoutOrganization() {
        return WITHOUT_ORGANIZATION;
    }

    /**
     * The catalog carries the list's version, fields and rows exactly as the list returns them for the same read, so
     * custom rates follow the list's toggle rules and a save sends back a version that matches its fields.
     */
    CustomModelPriceCatalog of(@NonNull String organizationId, @NonNull ModelPriceRows rows,
            boolean customRatesEnabled) {
        CustomModelPriceList list = ModelPriceMapper.INSTANCE.toList(rows, customRatesEnabled);
        var catalog = WITHOUT_ORGANIZATION.toBuilder()
                .version(list.version())
                .fields(list.fields())
                .builtInFields(list.builtInFields())
                .customRatesEnabled(list.customRatesEnabled());
        if (rows.rows().isEmpty()) {
            return catalog.build();
        }
        PriceLayers layers = ModelPriceList.builder()
                .organizationId(organizationId)
                .version(rows.version())
                .rows(rows.rows().stream().map(ModelPriceRow::price).toList())
                .build()
                .toLayers(customRatesEnabled);
        List<RowEntry> rowEntries = IntStream.range(0, rows.rows().size())
                .mapToObj(index -> rowEntry(rows.rows().get(index), list.rows().get(index), layers,
                        customRatesEnabled))
                .toList();
        Map<BuiltInModelPrice, CustomModelPriceCatalogEntry> takingRows = new HashMap<>();
        rowEntries.forEach(rowEntry -> rowEntry.replaces()
                .forEach(builtIn -> takingRows.putIfAbsent(builtIn, rowEntry.entry())));
        return catalog
                .entries(Stream.concat(
                        rowEntries.stream().map(RowEntry::entry),
                        DEFAULTS.stream().flatMap(defaultEntry -> listed(defaultEntry,
                                takingRows.get(defaultEntry.builtIn()), layers)))
                        .toList())
                .build();
    }

    // A default goes only when a row of its own model and provider takes its spans. Under a row of another name or
    // provider it stays, priced as its spans now are and naming that row: a dated model keeps its own output rate under
    // a row that only sets input, and the pages still find the built-in price under the default's own name.
    private Stream<CustomModelPriceCatalogEntry> listed(Default defaultEntry,
            @Nullable CustomModelPriceCatalogEntry takingRow, PriceLayers layers) {
        BuiltInModelPrice builtIn = defaultEntry.builtIn();
        if (takingRow == null) {
            return Stream.of(defaultEntry.entry());
        }
        if (isNamedLike(takingRow, builtIn)) {
            return Stream.empty();
        }
        CustomModelPriceRates paid = ModelPriceResolver.resolve(builtIn.modelName(), builtIn.provider(), layers)
                .map(ModelPriceCatalog::pricesOf)
                .orElse(CustomModelPriceRates.NONE);
        return Stream.of(defaultEntry.entry().toBuilder()
                .prices(paid)
                .pricedBy(CustomModelPriceRowRef.builder()
                        .model(takingRow.model())
                        .provider(takingRow.provider())
                        .build())
                .build());
    }

    private boolean isNamedLike(CustomModelPriceCatalogEntry row, BuiltInModelPrice builtIn) {
        return isNamedLike(row.model(), row.provider(), builtIn);
    }

    private boolean isNamedLike(String model, String provider, BuiltInModelPrice builtIn) {
        return provider.equalsIgnoreCase(builtIn.provider())
                && ModelPriceTable.rowModelName(model).equals(ModelPriceTable.rowModelName(builtIn.modelName()));
    }

    // Spans skip a row the toggle sets aside, but the pages still list it and send it back on a save, so it stands in
    // for the default of its own name: the pages key both by model and provider and would list that model twice.
    private List<BuiltInModelPrice> namesakesOf(CustomModelPrice row) {
        return DEFAULTS.stream()
                .map(Default::builtIn)
                .filter(builtIn -> isNamedLike(row.modelName(), row.provider(), builtIn))
                .toList();
    }

    private RowEntry rowEntry(ModelPriceRow row, CustomModelPriceRow listedRow, PriceLayers layers,
            boolean customRatesEnabled) {
        CustomModelPrice price = row.price();
        Optional<PriceMatch> match = ModelPriceResolver.resolve(price.modelName(), price.provider(), layers);
        var entry = CustomModelPriceCatalogEntry.builder()
                .model(price.modelName())
                .provider(price.provider())
                .row(listedRow);
        return switch (price.kind()) {
            case FIXED -> {
                Optional<BuiltInModelPrice> base = match.map(PriceMatch::builtIn);
                boolean layered = ModelPriceList.isLayered(price, customRatesEnabled);
                yield RowEntry.builder()
                        .entry(entry.type(fixedType(base.isPresent(), layered))
                                .mode(base.map(BuiltInModelPrice::mode).orElse(null))
                                .builtIn(base.map(ModelPriceCatalog::builtInRates).orElse(null))
                                .prices(match.map(ModelPriceCatalog::pricesOf).orElse(CustomModelPriceRates.NONE))
                                .build())
                        .replaces(layered ? replacedBy(price, base, layers) : namesakesOf(price))
                        .build();
            }
            case ALIAS -> {
                List<BuiltInModelPrice> shadowed = replacedBy(price, Optional.empty(), layers);
                // Deleting the alias brings this built-in price back, so its entry carries it.
                Optional<BuiltInModelPrice> hidden = shadowed.stream().findFirst();
                yield RowEntry.builder()
                        .entry(entry.type(CustomModelPriceCatalogType.ALIAS)
                                .mode(hidden.map(BuiltInModelPrice::mode).orElse(null))
                                .builtIn(hidden.map(ModelPriceCatalog::builtInRates).orElse(null))
                                .prices(CustomModelPriceRates.NONE)
                                .aliasPrices(aliasPrices(price, match))
                                .build())
                        .replaces(shadowed)
                        .build();
            }
        };
    }

    // A row the toggle sets aside prices nothing, so its spans pay the built-in price, as its default's would.
    private CustomModelPriceCatalogType fixedType(boolean hasBase, boolean layered) {
        if (!hasBase) {
            return CustomModelPriceCatalogType.CUSTOM;
        }
        return layered ? CustomModelPriceCatalogType.OVERRIDE : CustomModelPriceCatalogType.DEFAULT;
    }

    // A row can find its base through a looser spelling (a date stripped) or the vendor its name starts with, while
    // spans named like the built-in price itself still get the built-in price: then that price keeps its own entry.
    private boolean pricesOwnSpansOf(BuiltInModelPrice builtIn, CustomModelPrice row, PriceLayers layers) {
        return ModelPriceResolver.resolve(builtIn.modelName(), builtIn.provider(), layers)
                .map(PriceMatch::customRow)
                .filter(row::equals)
                .isPresent();
    }

    // A row takes the spans of every default whose spelling leads to it. Without a provider, it takes them on every
    // provider.
    private List<BuiltInModelPrice> replacedBy(CustomModelPrice row, Optional<BuiltInModelPrice> base,
            PriceLayers layers) {
        return Stream.of(
                base.stream(),
                ModelPriceResolver.resolve(row.modelName(), row.provider(), PriceLayers.BUILT_IN_ONLY)
                        .map(PriceMatch::builtIn)
                        .stream(),
                // The spellings drop a name's first segment, as a row's match key does, so a row picked under a
                // gateway's or region's name (azure/eu/gpt-4o-mini) finds the dated defaults it takes only by that key.
                Stream.of(row.modelName().toLowerCase(Locale.ROOT), ModelPriceTable.rowModelName(row.modelName()))
                        .distinct()
                        .flatMap(spelling -> DEFAULTS_BY_SPELLING.getOrDefault(spelling, List.of()).stream()))
                .flatMap(Function.identity())
                .distinct()
                .filter(builtIn -> pricesOwnSpansOf(builtIn, row, layers))
                .toList();
    }

    // A span named like the alias pays the target's prices only when the alias decided its price, which it doesn't when
    // the target prices nothing. Without a target provider these are what a span with no provider pays: a span whose
    // own provider prices the target pays that provider's price instead.
    private @Nullable CustomModelPriceRates aliasPrices(CustomModelPrice alias, Optional<PriceMatch> match) {
        return match.filter(found -> alias.equals(found.customRow()))
                .map(ModelPriceCatalog::pricesOf)
                .orElse(null);
    }

    private CustomModelPriceCatalogEntry defaultEntry(BuiltInModelPrice builtIn) {
        CustomModelPriceRates rates = builtInRates(builtIn);
        return CustomModelPriceCatalogEntry.builder()
                .model(builtIn.modelName())
                .provider(builtIn.provider())
                .type(CustomModelPriceCatalogType.DEFAULT)
                .mode(builtIn.mode())
                .builtIn(rates)
                .prices(rates)
                .build();
    }

    // A built-in price without token rates (0/0 included) prices no span, and one billed per character or per second
    // never reads token rates.
    private boolean isPricedPerToken(ModelPrice price) {
        return price.hasTokenPrices() && !price.isPricedPerUnit();
    }

    private CustomModelPriceRates builtInRates(BuiltInModelPrice builtIn) {
        return rates(builtIn.price(), builtIn.price(), null);
    }

    private CustomModelPriceRates pricesOf(PriceMatch match) {
        ModelPrice base = Optional.ofNullable(match.builtIn()).map(BuiltInModelPrice::price).orElse(null);
        return rates(match.price(), base, match.fixedRow());
    }

    private CustomModelPriceRates rates(ModelPrice price, @Nullable ModelPrice base, @Nullable CustomModelPrice row) {
        return CustomModelPriceRates.builder()
                .inputPrice(tokenRate(price.inputPrice(), base, row, CustomModelPrice::inputPerMillion))
                .outputPrice(tokenRate(price.outputPrice(), base, row, CustomModelPrice::outputPerMillion))
                .cacheReadPrice(cacheRate(price, base, row, ModelPrice::cacheReadInputTokenPrice,
                        CustomModelPrice::cacheReadPerMillion))
                .cacheWritePrice(cacheRate(price, base, row, ModelPrice::cacheCreationInputTokenPrice,
                        CustomModelPrice::cacheWritePerMillion))
                .build();
    }

    private @Nullable String tokenRate(BigDecimal rate, @Nullable ModelPrice base, @Nullable CustomModelPrice row,
            Function<CustomModelPrice, BigDecimal> rowRate) {
        return base != null || setsRate(row, rowRate) ? perMillion(rate) : null;
    }

    // A cache rate of 0 is no cache rate, as the calculator then bills cached tokens at the input rate. It's shown
    // only when the row set it, or when pricing the row turned a built-in cache rate into it.
    private @Nullable String cacheRate(ModelPrice price, @Nullable ModelPrice base, @Nullable CustomModelPrice row,
            Function<ModelPrice, BigDecimal> rate, Function<CustomModelPrice, BigDecimal> rowRate) {
        boolean set = rate.apply(price).signum() > 0
                || (base != null && rate.apply(base).signum() > 0)
                || setsRate(row, rowRate);
        return set ? perMillion(rate.apply(price)) : null;
    }

    private boolean setsRate(@Nullable CustomModelPrice row, Function<CustomModelPrice, BigDecimal> rowRate) {
        return row != null && rowRate.apply(row) != null;
    }

    private String perMillion(BigDecimal perToken) {
        return perToken.movePointRight(6).stripTrailingZeros().toPlainString();
    }
}

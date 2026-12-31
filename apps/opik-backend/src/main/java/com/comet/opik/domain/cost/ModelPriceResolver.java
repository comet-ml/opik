package com.comet.opik.domain.cost;

import com.comet.opik.infrastructure.llm.customllm.CustomLlmModelNameChecker;
import com.google.common.base.Suppliers;
import lombok.Builder;
import lombok.NonNull;
import lombok.experimental.UtilityClass;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import javax.annotation.Nullable;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Finds the price for a model name and provider. The organization's rows come first: every spelling of the name under
 * the provider and then its siblings, each followed by the spellings that keep a vendor prefix, which only a row named
 * the way LiteLLM files a gateway's models matches, then {@link CustomModelPrice#ANY_PROVIDER}. Then the built-in
 * rows: the provider and the providers LiteLLM files the same vendor's other models under, each tried with every
 * spelling, and last the provider a model-name prefix names, unless the span's provider files the full
 * {@code <vendor>/<model>} name at a price of its own ({@link #replacesVendorPrice}). A span none of them prices then
 * gets the price its provider files under that full name.
 */
@Slf4j
@UtilityClass
class ModelPriceResolver {

    // Both hyphen-separated (2025-12-17) and compact (20251217) date suffixes. Anthropic ships
    // compact dates on every dated model id (claude-haiku-4-5-20251001), so without the optional
    // separators a compact-dated name only ever prices when it is present verbatim in the price
    // table -- any name needing normalization (dot form, an `alias_of` entry, or a release the
    // daily LiteLLM sync has not picked up yet) silently fell through to a zero cost.
    private static final Pattern DATE_SUFFIX_PATTERN = Pattern
            .compile("-\\d{4}-?(0[1-9]|1[0-2])-?(0[1-9]|[12]\\d|3[01])$");
    private static final Pattern VERSION_SUFFIX_PATTERN = Pattern.compile(":\\d+$");
    private static final String OPENROUTER_PROVIDER = "openrouter";

    enum NameForm {
        EXACT,
        LOWER_CASED,
        NORMALIZED,
        DATE_STRIPPED,
        NORMALIZED_DATE_STRIPPED,
        VERSION_STRIPPED,
        NORMALIZED_VERSION_STRIPPED;

        boolean isStripped() {
            return switch (this) {
                case EXACT, LOWER_CASED, NORMALIZED -> false;
                case DATE_STRIPPED, NORMALIZED_DATE_STRIPPED, VERSION_STRIPPED, NORMALIZED_VERSION_STRIPPED -> true;
            };
        }
    }

    /**
     * The price to bill, and the row the span matched: the organization's {@code customRow}, else a built-in one. For
     * an alias, {@code targetRow} is the organization's row it led to, if it led to one. {@code builtIn} is the
     * built-in row under the price: the one matched, or the base an organization row's rates replace.
     * {@code pricedOnlyByFullName} is set when no lookup but the last, by the full {@code <vendor>/<model>} name, found
     * a price.
     */
    @Builder(toBuilder = true)
    record PriceMatch(@NonNull ModelPrice price, @NonNull String provider, @NonNull NameForm nameForm,
            @Nullable CustomModelPrice customRow, @Nullable CustomModelPrice targetRow,
            @Nullable BuiltInModelPrice builtIn, boolean pricedOnlyByFullName) {

        /** The organization's fixed row whose rates the price carries: the matched row, or the one an alias led to. */
        @Nullable CustomModelPrice fixedRow() {
            return customRow != null && customRow.kind() == CustomModelPrice.Kind.FIXED ? customRow : targetRow;
        }
    }

    @Builder(toBuilder = true)
    private record CustomMatch(@NonNull CustomModelPrice row, @NonNull String provider, @NonNull NameForm nameForm,
            boolean throughVendorPrefix) {
    }

    Optional<PriceMatch> resolve(@Nullable String modelName, @Nullable String provider) {
        return resolve(modelName, provider, PriceLayers.BUILT_IN_ONLY);
    }

    /**
     * The price the organization's rows are checked, listed and based on. It leaves out the prices
     * {@link #resolveForProvider} finds by the full name, which only go to spans no row and no other lookup prices.
     */
    Optional<PriceMatch> resolve(@Nullable String modelName, @Nullable String provider, @NonNull PriceLayers layers) {
        if (StringUtils.isBlank(modelName)) {
            return Optional.empty();
        }
        return findPrice(modelName, ProviderRegistry.resolve(provider, modelName), layers, true);
    }

    /**
     * The price of a span. CostService needs the resolved provider for usage too, so it resolves it once per span and
     * passes it in here.
     */
    Optional<PriceMatch> resolveForProvider(@Nullable String modelName, @NonNull Optional<String> resolvedProvider,
            @NonNull PriceLayers layers) {
        if (StringUtils.isBlank(modelName)) {
            return Optional.empty();
        }
        Optional<PriceMatch> match = findPrice(modelName, resolvedProvider, layers, true)
                .or(() -> resolvedProvider
                        .flatMap(provider -> findUnderFullName(modelName, ProviderRegistry.priceLookupOrder(provider),
                                spellings(ModelPriceTable.parseModelName(modelName))))
                        .map(found -> found.toBuilder().pricedOnlyByFullName(true).build()));
        if (log.isDebugEnabled()) {
            match.ifPresentOrElse(
                    found -> log.debug("Found model price, model '{}', provider '{}', name form '{}'", modelName,
                            found.provider(), found.nameForm()),
                    () -> log.debug("No model price found, model '{}', provider '{}'", modelName,
                            resolvedProvider.orElse(null)));
        }
        return match;
    }

    Optional<CustomModelPrice> matchingCustomRow(@NonNull String modelName, @NonNull String provider,
            @NonNull PriceLayers layers) {
        List<String> lookupOrder = ProviderRegistry.resolve(provider, modelName)
                .map(ProviderRegistry::priceLookupOrder)
                .orElse(List.of());
        return firstCustomRows(modelName, List.of(lookupOrder), layers).stream().findFirst();
    }

    /**
     * The organization row, aliases included, that a span named {@code modelName} matches first under each provider
     * lookup order, distinct. An empty lookup order stands for a provider with no rows of its own. The spellings are
     * built once for all of them.
     */
    List<CustomModelPrice> firstCustomRows(@NonNull String modelName, @NonNull List<List<String>> lookupOrders,
            @NonNull PriceLayers layers) {
        if (!layers.hasRows()) {
            return List.of();
        }
        Map<String, NameForm> spellings = spellings(ModelPriceTable.parseModelName(modelName));
        Supplier<Map<String, NameForm>> gatewaySpellings = lazyGatewaySpellings(modelName, spellings);
        Supplier<Map<String, NameForm>> plainSpellings = lazyCustomProviderPlainSpellings(modelName, spellings);
        return lookupOrders.stream()
                .map(lookupOrder -> findCustom(layers, lookupOrder, spellings, gatewaySpellings, plainSpellings,
                        true))
                .flatMap(Optional::stream)
                .map(CustomMatch::row)
                .distinct()
                .toList();
    }

    /**
     * The providers, sorted, under which the organization has a row a span named {@code modelName} would match: the
     * rows a span with no provider misses, as it only reaches {@link CustomModelPrice#ANY_PROVIDER} rows.
     */
    List<String> rowProvidersOf(@NonNull String modelName, @NonNull PriceLayers layers) {
        if (!layers.hasRows()) {
            return List.of();
        }
        Map<String, NameForm> spellings = spellings(ModelPriceTable.parseModelName(modelName));
        Map<String, NameForm> plainSpellings = customProviderPlainSpellings(modelName, spellings);
        return layers.rowProviders().stream()
                .filter(provider -> findCustomUnder(layers, provider, spellings, true, row -> true)
                        .or(() -> findCustomUnder(layers, provider, plainSpellings, true, row -> true))
                        .isPresent())
                .sorted()
                .toList();
    }

    /**
     * The built-in price a span of this model gets under each provider that files one of its spellings, sorted by
     * provider: how an any-provider row's spans are priced without it. The providers come from an index, so this
     * doesn't try every provider.
     */
    List<PriceMatch> builtInMatchesUnderEveryProvider(@NonNull String modelName) {
        Map<String, NameForm> spellings = spellings(ModelPriceTable.parseModelName(modelName));
        return spellings.keySet().stream()
                .flatMap(spelling -> ModelPriceTable.providersOf(spelling).stream())
                .distinct()
                .sorted()
                .map(provider -> findBuiltIn(modelName, Optional.of(provider),
                        ProviderRegistry.priceLookupOrder(provider), spellings))
                .flatMap(Optional::stream)
                .toList();
    }

    private Optional<PriceMatch> findPrice(String modelName, Optional<String> resolvedProvider, PriceLayers layers,
            boolean followAliases) {
        List<String> lookupOrder = resolvedProvider.map(ProviderRegistry::priceLookupOrder).orElse(List.of());
        // The price keys are stored without a provider prefix (LiteLLM sends "openai/gpt-4o"), so every spelling is
        // derived from the prefix-free name.
        String name = ModelPriceTable.parseModelName(modelName);
        if (!layers.hasRows() && !lookupOrder.isEmpty()) {
            Optional<PriceMatch> exact = findExact(name, lookupOrder.getFirst());
            if (exact.isPresent()) {
                return exact;
            }
        }
        Map<String, NameForm> spellings = spellings(name);
        Supplier<Map<String, NameForm>> gatewaySpellings = lazyGatewaySpellings(modelName, spellings);
        Supplier<Map<String, NameForm>> plainSpellings = lazyCustomProviderPlainSpellings(modelName, spellings);
        Optional<CustomMatch> custom = findCustom(layers, lookupOrder, spellings, gatewaySpellings, plainSpellings,
                followAliases);
        if (custom.isPresent() && custom.get().row().kind() == CustomModelPrice.Kind.ALIAS) {
            CustomMatch alias = custom.get();
            Optional<PriceMatch> target = resolveAliasTarget(alias.row(), resolvedProvider, layers);
            // Token rates would bill a model priced per character or per second for tokens its spans never log.
            if (target.isPresent() && !target.get().price().isPricedPerUnit()) {
                Optional<PriceMatch> builtIn = findBuiltIn(modelName, resolvedProvider, lookupOrder, spellings);
                if (builtIn.map(match -> match.price().isPricedPerUnit()).orElse(false)) {
                    return builtIn;
                }
            }
            return target
                    .map(match -> match.toBuilder()
                            .provider(alias.provider())
                            .nameForm(alias.nameForm())
                            .customRow(alias.row())
                            .targetRow(match.customRow())
                            .build())
                    .or(() -> findBuiltIn(modelName, resolvedProvider, lookupOrder, spellings));
        }
        // The catalog shows a row picked under a gateway's name over the gateway's own entry, so the rates it leaves
        // blank come from that entry too, not from the vendor's row the prefix-free spellings reach.
        Optional<PriceMatch> builtIn = custom.filter(CustomMatch::throughVendorPrefix)
                .flatMap(gatewayMatch -> findUnder(lookupOrder, gatewaySpellings.get()))
                .or(() -> findBuiltIn(modelName, resolvedProvider, lookupOrder, spellings));
        // Token rates, audio and reasoning rates included, are never read for a model billed per character or per
        // second, so a row that sets only those leaves its built-in price. Unit rates do apply to it.
        boolean pricedPerUnit = builtIn.map(match -> match.price().isPricedPerUnit()).orElse(false);
        if (custom.isEmpty() || (pricedPerUnit && !setsAUnitRate(custom.get().row()))) {
            return builtIn;
        }
        CustomMatch fixed = custom.get();
        // A row that sets no rate, over no built-in price, prices nothing: billing it would charge 0 as the
        // organization's price, and an alias to it would skip the span's own built-in row.
        if (builtIn.isEmpty() && !setsAnyRate(fixed.row())) {
            return Optional.empty();
        }
        ModelPrice base = builtIn.map(PriceMatch::price).orElseGet(ModelPrice::empty);
        return Optional.of(PriceMatch.builder()
                .price(ModelPriceMerger.merge(base, fixed.row(), layers))
                .provider(fixed.provider())
                .nameForm(fixed.nameForm())
                .customRow(fixed.row())
                .builtIn(builtIn.map(PriceMatch::builtIn).orElse(null))
                .build());
    }

    // With no organization rows, the exact name under the first provider is the first pair findBuiltIn tries, and the
    // one most spans hit, so trying it alone first skips building the other spellings on every span insert and update.
    private Optional<PriceMatch> findExact(String name, String provider) {
        return Optional.ofNullable(ModelPriceTable.get(name, provider))
                .map(builtIn -> PriceMatch.builder()
                        .price(builtIn.price())
                        .provider(provider)
                        .nameForm(NameForm.EXACT)
                        .builtIn(builtIn)
                        .build());
    }

    private boolean setsAUnitRate(CustomModelPrice row) {
        return row.customRates().stream().anyMatch(rate -> !ModelPriceField.splitsTokens(rate.fieldKey()));
    }

    private boolean setsAnyRate(CustomModelPrice row) {
        return row.inputPerMillion() != null || row.outputPerMillion() != null || row.cacheReadPerMillion() != null
                || row.cacheWritePerMillion() != null || row.hasCustomRates();
    }

    private Optional<PriceMatch> findBuiltIn(String modelName, Optional<String> resolvedProvider,
            List<String> lookupOrder, Map<String, NameForm> spellings) {
        if (resolvedProvider.isEmpty()) {
            return Optional.empty();
        }
        return findUnder(lookupOrder, spellings)
                .or(() -> findUnderModelPrefix(modelName, lookupOrder, spellings)
                        .map(vendorMatch -> findUnderFullName(modelName, lookupOrder, spellings)
                                .filter(ownMatch -> replacesVendorPrice(ownMatch, vendorMatch))
                                .orElse(vendorMatch)));
    }

    // OpenRouter sends a call to one of many providers, each at its own price, and lists the price of one of them, often
    // the cheapest, so the vendor's price is closer to the bill. A gateway that charges the vendor's input and output
    // rates can leave out others it charges too: gmi's gpt-4o has no cache rate. A dated name the vendor prices exactly
    // keeps that price over the gateway's undated row. Token rates would bill a model priced per character or per second
    // for tokens its spans never log.
    boolean replacesVendorPrice(@NonNull PriceMatch ownMatch, @NonNull PriceMatch vendorMatch) {
        if (OPENROUTER_PROVIDER.equals(ownMatch.provider())) {
            return false;
        }
        ModelPrice own = ownMatch.price();
        ModelPrice vendor = vendorMatch.price();
        boolean sameTextRates = own.inputPrice().compareTo(vendor.inputPrice()) == 0
                && own.outputPrice().compareTo(vendor.outputPrice()) == 0;
        boolean lacksARate = sameTextRates && !own.hasEveryRateOf(vendor);
        boolean looserName = ownMatch.nameForm().isStripped() && !vendorMatch.nameForm().isStripped();
        return !lacksARate && !looserName && own.isPricedPerUnit() == vendor.isPricedPerUnit();
    }

    // The target is looked up with alias rows ignored: one hop, so an alias can never reach another alias or itself.
    // Built-in prices are filed per provider, so a target without a provider found nothing for a span with none, or on
    // one that doesn't price it: then the one provider that prices the target under its exact name stands in.
    private Optional<PriceMatch> resolveAliasTarget(CustomModelPrice alias, Optional<String> spanProvider,
            PriceLayers layers) {
        String targetModel = alias.aliasModelName();
        if (StringUtils.isBlank(targetModel)) {
            return Optional.empty();
        }
        if (StringUtils.isNotBlank(alias.aliasProvider())) {
            return findPrice(targetModel, ProviderRegistry.resolve(alias.aliasProvider(), targetModel), layers, false);
        }
        return findPrice(targetModel, spanProvider, layers, false)
                .or(() -> onlyProviderPricing(targetModel, layers)
                        .flatMap(provider -> findPrice(targetModel, ProviderRegistry.resolve(provider, targetModel),
                                layers, false)));
    }

    /**
     * The provider that prices {@code modelName} under exactly that name, as the catalog lists it, when only one does:
     * through a built-in price or an organization's fixed row filed under it. {@code azure/gpt-4o} is another name, so
     * only openai prices {@code gpt-4o}.
     */
    private Optional<String> onlyProviderPricing(@NonNull String modelName, @NonNull PriceLayers layers) {
        String name = modelName.trim();
        String key = ModelPriceTable.parseModelName(name);
        Set<String> providers = new HashSet<>(layers.fixedRowProvidersNamed(name));
        Stream.of(key, key.toLowerCase(Locale.ROOT))
                .distinct()
                .flatMap(spelling -> ModelPriceTable.providersOf(spelling).stream()
                        .filter(provider -> name.equalsIgnoreCase(ModelPriceTable.get(spelling, provider).modelName())))
                .map(provider -> provider.toLowerCase(Locale.ROOT))
                .forEach(providers::add);
        return providers.size() == 1 ? providers.stream().findFirst() : Optional.empty();
    }

    private Optional<CustomMatch> findCustom(PriceLayers layers, List<String> lookupOrder,
            Map<String, NameForm> spellings, Supplier<Map<String, NameForm>> gatewaySpellings,
            Supplier<Map<String, NameForm>> plainSpellings, boolean followAliases) {
        if (!layers.hasRows()) {
            return Optional.empty();
        }
        for (String candidateProvider : lookupOrder) {
            Optional<CustomMatch> match = findCustomUnder(layers, candidateProvider, spellings, followAliases,
                    row -> true)
                    .or(() -> findCustomUnder(layers, candidateProvider, gatewaySpellings.get(), followAliases,
                            ModelPriceResolver::isNamedUnderItsProvider)
                            .map(found -> found.toBuilder().throughVendorPrefix(true).build()));
            if (match.isPresent()) {
                return match;
            }
        }
        return findCustomUnder(layers, CustomModelPrice.ANY_PROVIDER, spellings, followAliases, row -> true)
                .or(() -> Stream.concat(lookupOrder.stream(), Stream.of(CustomModelPrice.ANY_PROVIDER))
                        .map(provider -> findCustomUnder(layers, provider, plainSpellings.get(), followAliases,
                                row -> true))
                        .flatMap(Optional::stream)
                        .findFirst());
    }

    private Optional<CustomMatch> findCustomUnder(PriceLayers layers, String provider,
            Map<String, NameForm> spellings, boolean followAliases, Predicate<CustomModelPrice> accepts) {
        for (Map.Entry<String, NameForm> spelling : spellings.entrySet()) {
            CustomModelPrice row = layers.find(spelling.getKey(), provider);
            if (row != null && (followAliases || row.kind() == CustomModelPrice.Kind.FIXED) && accepts.test(row)) {
                return Optional.of(CustomMatch.builder()
                        .row(row)
                        .provider(provider)
                        .nameForm(spelling.getValue())
                        .build());
            }
        }
        return Optional.empty();
    }

    // Duplicates are dropped by exact string, never ignoring case: most price keys are lower case, so a name that
    // differs from its lower-case spelling only in letter case ("GPT-5-MINI") still needs that lookup. The normalize and
    // strip helpers lower-case too, so a spelling that only changed case is labelled LOWER_CASED wherever it first
    // appears: "GPT-5.2" misses as sent and normalized, then its date strip removes nothing and finds "gpt-5.2". The
    // label never changes the order spellings are tried in.
    static Set<String> spellingsOf(@NonNull String modelName) {
        return spellings(ModelPriceTable.parseModelName(modelName)).keySet();
    }

    private Map<String, NameForm> spellings(String modelName) {
        String lowerCased = modelName.toLowerCase(Locale.ROOT);
        String normalized = normalize(modelName);
        Map<String, NameForm> spellings = new LinkedHashMap<>();
        spellings.putIfAbsent(modelName, NameForm.EXACT);
        add(spellings, normalized, lowerCased, NameForm.NORMALIZED);
        add(spellings, stripDateSuffix(modelName), lowerCased, NameForm.DATE_STRIPPED);
        spellings.putIfAbsent(stripDateSuffix(normalized), NameForm.NORMALIZED_DATE_STRIPPED);
        add(spellings, stripVersionSuffix(modelName), lowerCased, NameForm.VERSION_STRIPPED);
        spellings.putIfAbsent(stripVersionSuffix(normalized), NameForm.NORMALIZED_VERSION_STRIPPED);
        return spellings;
    }

    private Supplier<Map<String, NameForm>> lazyGatewaySpellings(String modelName, Map<String, NameForm> spellings) {
        return Suppliers.memoize(() -> gatewaySpellings(modelName, spellings));
    }

    // LiteLLM files a gateway's models as <gateway>/<vendor>/<model>, so a row picked from the built-in list is keyed
    // by <vendor>/<model>, while the gateway's own API names its spans <vendor>/<model> and every spelling above drops
    // the vendor. They are tried last, and only against rows named under their own provider, so custom-llm/local/x on
    // ollama:local still prices only spans named <anything>/local/x.
    private Map<String, NameForm> gatewaySpellings(String modelName, Map<String, NameForm> spellings) {
        if (ModelPriceTable.parseModelName(modelName).equals(modelName)) {
            return Map.of();
        }
        Map<String, NameForm> gatewaySpellings = new LinkedHashMap<>(spellings(modelName));
        gatewaySpellings.keySet().removeAll(spellings.keySet());
        return gatewaySpellings;
    }

    private Supplier<Map<String, NameForm>> lazyCustomProviderPlainSpellings(String modelName,
            Map<String, NameForm> spellings) {
        return Suppliers.memoize(() -> customProviderPlainSpellings(modelName, spellings));
    }

    // The playground and experiments log a custom provider's model by the id Opik routes it with,
    // custom-llm/<provider name>/<model>, while the online evaluation judge logs the <model> the provider answers with.
    // So the id is also looked up by the key that <model> has, after every other lookup, so a row named as the span
    // wins. Without a provider name (custom-llm/<model>) one more segment is dropped, which is how a row named <model>
    // is keyed anyway.
    private Map<String, NameForm> customProviderPlainSpellings(String modelName, Map<String, NameForm> spellings) {
        if (!CustomLlmModelNameChecker.isCustomLlmModel(modelName)) {
            return Map.of();
        }
        String afterPrefix = modelName.substring(CustomLlmModelNameChecker.CUSTOM_LLM_MODEL_PREFIX.length());
        String plainKey = ModelPriceTable.parseModelName(ModelPriceTable.parseModelName(afterPrefix));
        Map<String, NameForm> plainSpellings = new LinkedHashMap<>(spellings(plainKey));
        plainSpellings.keySet().removeAll(spellings.keySet());
        return plainSpellings;
    }

    private boolean isNamedUnderItsProvider(CustomModelPrice row) {
        int prefixEnd = row.modelName().indexOf('/');
        return prefixEnd > 0 && row.modelName().substring(0, prefixEnd).trim().equalsIgnoreCase(row.provider());
    }

    private void add(Map<String, NameForm> spellings, String spelling, String lowerCased, NameForm form) {
        spellings.putIfAbsent(spelling, spelling.equals(lowerCased) ? NameForm.LOWER_CASED : form);
    }

    private Optional<PriceMatch> findUnder(List<String> providers, Map<String, NameForm> spellings) {
        for (String candidateProvider : providers) {
            for (Map.Entry<String, NameForm> spelling : spellings.entrySet()) {
                BuiltInModelPrice builtIn = ModelPriceTable.get(spelling.getKey(), candidateProvider);
                if (builtIn != null) {
                    return Optional.of(PriceMatch.builder()
                            .price(builtIn.price())
                            .provider(candidateProvider)
                            .nameForm(spelling.getValue())
                            .builtIn(builtIn)
                            .build());
                }
            }
        }
        return Optional.empty();
    }

    // An aggregator can carry a model whose price row lives under its origin provider: BudgetGuard prices
    // "perplexity/sonar" with provider "openrouter", and the row is filed under "perplexity". This runs only after
    // every primary lookup missed, so it never changes a match a caller's provider already finds.
    private Optional<PriceMatch> findUnderModelPrefix(String modelName, List<String> lookupOrder,
            Map<String, NameForm> spellings) {
        int prefixSlash = modelName.indexOf('/');
        if (prefixSlash <= 0) {
            return Optional.empty();
        }
        String providerFromPrefix = ProviderRegistry.toLiteLlmName(modelName.substring(0, prefixSlash));
        if (lookupOrder.contains(providerFromPrefix)) {
            return Optional.empty();
        }
        return findUnder(ProviderRegistry.priceLookupOrder(providerFromPrefix), spellings);
    }

    // OpenRouter's meta-llama/llama-3.3-70b-instruct is filed under that whole name, while the other lookups drop the
    // vendor. A row without a rate, like openrouter/auto, prices nothing, so its spans still count as unpriced.
    private Optional<PriceMatch> findUnderFullName(String modelName, List<String> lookupOrder,
            Map<String, NameForm> spellings) {
        return findUnder(lookupOrder, gatewaySpellings(modelName, spellings))
                .filter(match -> match.price().hasTokenPrices() || match.price().isPricedPerUnit());
    }

    private String normalize(String modelName) {
        return modelName.replace('.', '-').toLowerCase(Locale.ROOT);
    }

    private String stripDateSuffix(String modelName) {
        return DATE_SUFFIX_PATTERN.matcher(modelName.toLowerCase(Locale.ROOT)).replaceFirst("");
    }

    private String stripVersionSuffix(String modelName) {
        return VERSION_SUFFIX_PATTERN.matcher(modelName.toLowerCase(Locale.ROOT)).replaceFirst("");
    }
}

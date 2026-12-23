package com.comet.opik.domain;

import com.comet.opik.api.EncryptedAuthConfig;
import com.comet.opik.api.LlmProvider;
import com.comet.opik.api.OpenRouterRegionResponse;
import com.comet.opik.api.ProviderApiKey;
import com.comet.opik.api.ProviderApiKeyUpdate;
import com.comet.opik.api.ProviderAuthCheck;
import com.comet.opik.api.ProviderAuthConfig;
import com.comet.opik.api.error.EntityAlreadyExistsException;
import com.comet.opik.api.error.ErrorMessage;
import com.comet.opik.api.validation.ProviderAuthConfigValidator;
import com.comet.opik.infrastructure.EncryptionUtils;
import com.comet.opik.infrastructure.OpikConfiguration;
import com.comet.opik.infrastructure.llm.customllm.AuthTokenException;
import com.comet.opik.infrastructure.llm.customllm.AuthTokenProvider;
import com.comet.opik.infrastructure.llm.customllm.ProviderBaseUrlGuard;
import com.comet.opik.infrastructure.llm.openrouter.OpenRouterDecisionModel;
import com.comet.opik.infrastructure.llm.openrouter.OpenRouterRegion;
import com.comet.opik.infrastructure.net.DestinationGuardException;
import com.comet.opik.utils.MaskedHeaderValues;
import com.google.inject.ImplementedBy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.ListUtils;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.lang3.StringUtils;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import ru.vyarus.guicey.jdbi3.tx.TransactionTemplate;

import java.sql.SQLIntegrityConstraintViolationException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.comet.opik.infrastructure.FreeModelConfig.FREE_MODEL_PROVIDER_ID;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.READ_ONLY;
import static com.comet.opik.infrastructure.db.TransactionTemplateAsync.WRITE;

@ImplementedBy(LlmProviderApiKeyServiceImpl.class)
public interface LlmProviderApiKeyService {

    ProviderApiKey find(UUID id, String workspaceId);

    ProviderApiKey.ProviderApiKeyPage find(String workspaceId);

    List<ProviderApiKey> findByProviders(String workspaceId, Set<LlmProvider> providers);

    ProviderApiKey saveApiKey(ProviderApiKey providerApiKey, String userName, String workspaceId);

    void updateApiKey(UUID id, ProviderApiKeyUpdate providerApiKeyUpdate, String userName, String workspaceId);

    void delete(Set<UUID> ids, String workspaceId);

    ProviderAuthCheck.Result testAuthConfig(ProviderAuthCheck request, String workspaceId);

    OpenRouterRegionResponse getOpenRouterRegion(String workspaceId);
}

@Slf4j
@Singleton
@RequiredArgsConstructor(onConstructor_ = @Inject)
class LlmProviderApiKeyServiceImpl implements LlmProviderApiKeyService {

    // read by the custom LLM client: the API key or fetched token goes out under this header name
    private static final String AUTH_HEADER_NAME_CONFIG_KEY = "auth_header_name";
    private static final String PROVIDER_API_KEY_ALREADY_EXISTS = "Api key for this provider already exists";
    private static final String TOKEN_URL_REFUSED = "the auth_config token_url was refused: it must be a valid https URL"
            + " that resolves to a public address (self-hosted deployments with internal auth services can set"
            + " LLM_PROVIDER_TOKEN_AUTH_DESTINATION_GUARD=relaxed)";
    private final @NonNull IdGenerator idGenerator;
    private final @NonNull TransactionTemplate template;
    private final @NonNull OpikConfiguration configuration;
    private final @NonNull AuthTokenProvider authTokenProvider;
    private final @NonNull ProviderBaseUrlGuard providerBaseUrlGuard;

    @Override
    public ProviderApiKey find(@NonNull UUID id, @NonNull String workspaceId) {

        return template.inTransaction(READ_ONLY, handle -> {

            var repository = handle.attach(LlmProviderApiKeyDAO.class);

            return repository.fetch(id, workspaceId).orElseThrow(this::createNotFoundError);
        });
    }

    /**
     * Narrow read for the LLM request path: only the candidate provider types are loaded, so the
     * row mapper never decrypts the auth_config of providers that can't match the request.
     */
    @Override
    public List<ProviderApiKey> findByProviders(@NonNull String workspaceId, @NonNull Set<LlmProvider> providers) {
        return template.inTransaction(READ_ONLY, handle -> {
            var repository = handle.attach(LlmProviderApiKeyDAO.class);
            return repository.findByProviders(workspaceId, providers);
        });
    }

    /** The key the OpenRouter client would pick: the same lookup as {@code LlmProviderFactoryImpl}. */
    @Override
    public OpenRouterRegionResponse getOpenRouterRegion(@NonNull String workspaceId) {
        var workspaceBaseUrl = findByProviders(workspaceId, Set.of(LlmProvider.OPEN_ROUTER)).stream()
                .findFirst()
                .map(ProviderApiKey::baseUrl)
                .orElse(null);
        var clientConfig = configuration.getLlmProviderClient();
        var region = OpenRouterRegion.effective(workspaceBaseUrl, clientConfig.getOpenRouterUrl());
        var decisionsRegion = OpenRouterRegion.fromUrl(clientConfig.getOpenRouterDecisionsUrl());
        var unavailableDecisionModels = Arrays.stream(OpenRouterDecisionModel.values())
                .flatMap(model -> OpenRouterDecisionModel
                        .findUnservedRegion(model.getValue(), decisionsRegion, region)
                        .map(unservedRegion -> OpenRouterRegionResponse.UnavailableDecisionModel.builder()
                                .model(model.getValue())
                                .region(unservedRegion)
                                .build())
                        .stream())
                .toList();
        return OpenRouterRegionResponse.builder()
                .region(region)
                .unavailableDecisionModels(unavailableDecisionModels)
                .build();
    }

    @Override
    public ProviderApiKey.ProviderApiKeyPage find(@NonNull String workspaceId) {
        List<ProviderApiKey> providerApiKeys = template.inTransaction(READ_ONLY, handle -> {
            var repository = handle.attach(LlmProviderApiKeyDAO.class);
            return repository.find(workspaceId);
        });

        var content = new ArrayList<>(providerApiKeys);

        // Inject virtual free model provider if enabled
        var freeModelConfig = configuration.getFreeModel();
        if (freeModelConfig.isEnabled()) {
            // Model label shows actual model name (e.g., "gpt-4o-mini")
            // Frontend will append "(free)" suffix
            var virtualProvider = ProviderApiKey.builder()
                    .id(FREE_MODEL_PROVIDER_ID)
                    .provider(LlmProvider.OPIK_FREE)
                    .configuration(Map.of(
                            "models", freeModelConfig.getModel(),
                            "model_label", freeModelConfig.getActualModel()))
                    .readOnly(true)
                    .build();
            // Add at the end so user-configured providers are auto-selected by default in the Playground
            // (frontend selects the first provider/model when user hasn't made a selection yet)
            content.add(virtualProvider);
        }

        return new ProviderApiKey.ProviderApiKeyPage(
                0, content.size(), content.size(),
                content, List.of());
    }

    @Override
    public ProviderApiKey saveApiKey(@NonNull ProviderApiKey providerApiKey, @NonNull String userName,
            @NonNull String workspaceId) {
        // the free provider always comes from operator config, so a stored row is never used
        if (providerApiKey.provider() == LlmProvider.OPIK_FREE) {
            throw new BadRequestException("provider is built in and can't be saved, provider '%s'"
                    .formatted(LlmProvider.OPIK_FREE.getValue()));
        }
        validateHeaders(providerApiKey.headers());
        validateAuthHeaderName(providerApiKey.configuration());
        // nothing is stored yet, so this only refuses a masked value or a Host header
        MaskedHeaderValues.unmask(providerApiKey.headers(), Map.of(), false);
        validateDestinations(providerApiKey.baseUrl(), providerApiKey.provider(),
                providerApiKey.authConfig() == null ? null : providerApiKey.authConfig().value());
        UUID apiKeyId = idGenerator.generateId();

        // For non-custom providers, explicitly set providerName to null (ignore user input)
        // Providers that support naming keep their provider_name to allow multiple instances
        String providerName = providerApiKey.provider().supportsProviderName()
                ? providerApiKey.providerName()
                : null;

        var newProviderApiKey = providerApiKey.toBuilder()
                .id(apiKeyId)
                .providerName(providerName)
                .createdBy(userName)
                .lastUpdatedBy(userName)
                .build();

        try {
            template.inTransaction(WRITE, handle -> {

                var repository = handle.attach(LlmProviderApiKeyDAO.class);

                repository.save(workspaceId, newProviderApiKey);

                return newProviderApiKey;
            });

            return find(apiKeyId, workspaceId);
        } catch (UnableToExecuteStatementException e) {
            if (e.getCause() instanceof SQLIntegrityConstraintViolationException) {
                log.warn("Attempted to create duplicate provider: workspace='{}', provider='{}', providerName='{}'",
                        workspaceId, newProviderApiKey.provider(), newProviderApiKey.providerName());
                throw newConflict();
            } else {
                throw e;
            }
        }
    }

    @Override
    public void updateApiKey(@NonNull UUID id, @NonNull ProviderApiKeyUpdate providerApiKeyUpdate,
            @NonNull String userName,
            @NonNull String workspaceId) {

        // 404 before any destination lookup; validation resolves DNS, so it stays outside the write transaction
        var stored = find(id, workspaceId);
        validateHeaders(providerApiKeyUpdate.headers());
        validateAuthHeaderName(providerApiKeyUpdate.configuration());
        validateDestinations(providerApiKeyUpdate.baseUrl(), stored.provider(), providerApiKeyUpdate.authConfig());

        template.inTransaction(WRITE, handle -> {

            var repository = handle.attach(LlmProviderApiKeyDAO.class);

            ProviderApiKey providerApiKey = repository.fetch(id, workspaceId)
                    .orElseThrow(this::createNotFoundError);

            validateCredentialsResubmittedOnUrlChange(providerApiKeyUpdate, providerApiKey);
            boolean sameBaseUrl = providerApiKeyUpdate.baseUrl() == null
                    || Objects.equals(providerApiKeyUpdate.baseUrl(), providerApiKey.baseUrl());
            var update = providerApiKeyUpdate.toBuilder()
                    .headers(MaskedHeaderValues.unmask(
                            providerApiKeyUpdate.headers(), providerApiKey.headers(), sameBaseUrl))
                    .build();
            var authConfigUpdate = resolveAuthConfigUpdate(update, providerApiKey);

            repository.update(providerApiKey.id(),
                    workspaceId,
                    userName,
                    authConfigUpdate.effectiveUpdate(),
                    authConfigUpdate.clear(),
                    authConfigUpdate.authConfig());

            return null;
        });
    }

    @Override
    public ProviderAuthCheck.Result testAuthConfig(@NonNull ProviderAuthCheck request, @NonNull String workspaceId) {
        ProviderAuthConfig resolved = resolveAuthConfigForTest(request, workspaceId);
        try {
            return new ProviderAuthCheck.Result(authTokenProvider.testFetch(resolved));
        } catch (AuthTokenException exception) {
            // the message is user-facing and redacted by contract; a failed test is the caller's
            // configuration problem, not a server error
            log.info("Auth config test failed on workspace_id '{}': {}", workspaceId, exception.getMessage());
            throw new BadRequestException(exception.getMessage());
        }
    }

    /**
     * Request-only validation (provider_id-or-auth_config, recipe validity) lives in
     * {@link com.comet.opik.api.validation.ProviderAuthCheckValidator} at the API boundary; only
     * the rules that read the DB remain here.
     */
    private ProviderAuthConfig resolveAuthConfigForTest(ProviderAuthCheck request, String workspaceId) {
        ProviderApiKey storedProvider = request.providerId() != null
                ? find(request.providerId(), workspaceId)
                : null;
        if (storedProvider != null && !storedProvider.provider().routesThroughCustomLlmClient()) {
            throw new BadRequestException(
                    "auth_config is only supported for custom LLM, Bedrock, and Ollama providers");
        }

        ProviderAuthConfig incoming = request.authConfig();
        if (incoming == null || incoming.isEmpty()) {
            EncryptedAuthConfig stored = storedProvider.authConfig();
            if (stored == null) {
                throw new BadRequestException("the provider has no auth_config to test");
            }
            return stored.value();
        }

        EncryptedAuthConfig stored = storedProvider == null ? null : storedProvider.authConfig();
        return mergeSecretSentinels(incoming, stored == null ? null : stored.value());
    }

    private record AuthConfigUpdate(ProviderApiKeyUpdate effectiveUpdate, boolean clear,
            ProviderAuthConfig authConfig) {
    }

    /**
     * Maps the update's auth_config to the DAO binds: absent -> keep (null value, no clear),
     * empty object -> clear, otherwise validate + resolve {@code __SECRET__} sentinels against
     * the stored recipe -> set.
     */
    private AuthConfigUpdate resolveAuthConfigUpdate(ProviderApiKeyUpdate update, ProviderApiKey stored) {
        ProviderAuthConfig incoming = update.authConfig();
        if (incoming == null) {
            validateNoStaticKeyConflict(
                    update.apiKey() != null ? update.apiKey() : stored.apiKey(), stored.authConfig() != null);
            return new AuthConfigUpdate(update, false, null);
        }
        if (incoming.isEmpty()) {
            return new AuthConfigUpdate(update, true, null);
        }
        if (!stored.provider().routesThroughCustomLlmClient()) {
            throw new BadRequestException(
                    "auth_config is only supported for custom LLM, Bedrock, and Ollama providers");
        }
        var errors = ProviderAuthConfigValidator.validationErrors(incoming);
        if (!errors.isEmpty()) {
            throw new BadRequestException(String.join("; ", errors));
        }
        // only an api_key set in this same request conflicts: an update carrying none switches
        // the provider to token auth, which implicitly clears the stored static key below —
        // the dialog hides the key field in token mode, so the swap must be self-contained
        validateNoStaticKeyConflict(update.apiKey(), true);
        var merged = mergeSecretSentinels(incoming,
                stored.authConfig() == null ? null : stored.authConfig().value());
        var effectiveUpdate = update.apiKey() == null
                ? update.toBuilder().apiKey(EncryptionUtils.encrypt("")).build()
                : update;
        return new AuthConfigUpdate(effectiveUpdate, false, merged);
    }

    private void validateDestinations(String baseUrl, LlmProvider provider, ProviderAuthConfig authConfig) {
        providerBaseUrlGuard.validate(baseUrl, provider);
        if (authConfig != null && StringUtils.isNotBlank(authConfig.tokenUrl())) {
            try {
                authTokenProvider.validateTokenUrl(authConfig.tokenUrl());
            } catch (DestinationGuardException exception) {
                // no exception detail anywhere: it describes a user-supplied URL and how our network resolves it
                log.warn("Refused auth_config token_url");
                throw new BadRequestException(TOKEN_URL_REFUSED);
            }
        }
    }

    /**
     * Stored credentials must not follow a base_url change: the new destination requires the caller
     * to resubmit them.
     */
    private void validateCredentialsResubmittedOnUrlChange(ProviderApiKeyUpdate update, ProviderApiKey stored) {
        if (update.baseUrl() == null || Objects.equals(update.baseUrl(), stored.baseUrl())) {
            return;
        }
        ProviderAuthConfig incoming = update.authConfig();
        boolean clearsAuthConfig = incoming != null && incoming.isEmpty();
        boolean newAuthConfig = incoming != null && !clearsAuthConfig
                && ListUtils.emptyIfNull(incoming.credentials()).stream()
                        .noneMatch(credential -> ProviderAuthConfig.SECRET_SENTINEL.equals(credential.value()));
        // a new auth_config clears the stored static key (see resolveAuthConfigUpdate)
        boolean storedApiKeyKept = update.apiKey() == null && !newAuthConfig
                && stored.apiKey() != null && StringUtils.isNotBlank(EncryptionUtils.decrypt(stored.apiKey()));
        boolean storedAuthConfigKept = stored.authConfig() != null && !newAuthConfig && !clearsAuthConfig;
        // custom headers can carry credentials too, so they must be resent (or cleared with an empty map)
        boolean storedHeadersKept = update.headers() == null && MapUtils.isNotEmpty(stored.headers());
        if (storedApiKeyKept || storedAuthConfigKept || storedHeadersKept) {
            throw new BadRequestException("""
                    changing base_url requires resubmitting the provider credentials (api_key or auth_config) and \
                    headers""");
        }
    }

    private static void validateAuthHeaderName(Map<String, String> configuration) {
        if (configuration != null) {
            MaskedHeaderValues.validateNotHost(configuration.get(AUTH_HEADER_NAME_CONFIG_KEY));
        }
    }

    /**
     * Each header needs a name and a value, and names differ in more than case, as HTTP compares them ignoring it.
     * Messages name the header, never its value.
     */
    private void validateHeaders(Map<String, String> headers) {
        if (MapUtils.isEmpty(headers)) {
            return;
        }
        var names = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        headers.forEach((name, value) -> {
            if (StringUtils.isBlank(name)) {
                throw new BadRequestException("header names must not be blank");
            }
            if (value == null) {
                throw new BadRequestException("header value must not be null, header '%s'".formatted(name));
            }
            if (!names.add(name)) {
                throw new BadRequestException(
                        "header names must differ in more than case, header '%s'".formatted(name));
            }
        });
    }

    private void validateNoStaticKeyConflict(String encryptedApiKey, boolean authConfigPresent) {
        if (authConfigPresent && encryptedApiKey != null
                && StringUtils.isNotBlank(EncryptionUtils.decrypt(encryptedApiKey))) {
            throw new BadRequestException(
                    "api_key and auth_config cannot both be set; clear one of them (send auth_config as an empty object to clear it)");
        }
    }

    /**
     * Resolves {@code __SECRET__} sentinel values ("keep the stored secret") and enforces that a
     * secret flag can never be unset once saved. Sentinels are only accepted where the stored
     * recipe holds a secret under the same key — so a literal password that happens to look masked
     * can never be confused with "unchanged".
     */
    private ProviderAuthConfig mergeSecretSentinels(ProviderAuthConfig incoming, ProviderAuthConfig stored) {
        boolean hasSentinel = incoming.credentials().stream()
                .anyMatch(credential -> ProviderAuthConfig.SECRET_SENTINEL.equals(credential.value()));
        if (hasSentinel && stored != null && !Objects.equals(incoming.tokenUrl(), stored.tokenUrl())) {
            throw new BadRequestException(
                    "auth_config uses the secret sentinel with a different token_url; changing the destination requires resubmitting full credentials");
        }

        Map<String, ProviderAuthConfig.Credential> storedByKey = stored == null || stored.credentials() == null
                ? Map.of()
                : stored.credentials().stream()
                        .collect(Collectors.toMap(
                                ProviderAuthConfig.Credential::key, Function.identity(), (first, second) -> second));

        var mergedCredentials = incoming.credentials().stream()
                .map(credential -> {
                    var storedCredential = storedByKey.get(credential.key());
                    boolean lockedInStore = storedCredential != null && storedCredential.secret();
                    if (ProviderAuthConfig.SECRET_SENTINEL.equals(credential.value())) {
                        if (!lockedInStore) {
                            throw new BadRequestException(
                                    "credential '%s' uses the secret sentinel but no stored secret exists under that key; provide the value"
                                            .formatted(credential.key()));
                        }
                        return credential.toBuilder().value(storedCredential.value()).secret(true).build();
                    }
                    // once saved as secret, a credential stays secret
                    return lockedInStore && !credential.secret()
                            ? credential.toBuilder().secret(true).build()
                            : credential;
                })
                .toList();

        return incoming.toBuilder().credentials(mergedCredentials).build();
    }

    @Override
    public void delete(@NonNull Set<UUID> ids, @NonNull String workspaceId) {
        if (ids.isEmpty()) {
            log.info("ids list is empty, returning");
            return;
        }

        template.inTransaction(WRITE, handle -> {
            handle.attach(LlmProviderApiKeyDAO.class).delete(ids, workspaceId);
            return null;
        });
    }

    private EntityAlreadyExistsException newConflict() {
        log.info(PROVIDER_API_KEY_ALREADY_EXISTS);
        return new EntityAlreadyExistsException(new ErrorMessage(List.of(PROVIDER_API_KEY_ALREADY_EXISTS)));
    }

    private NotFoundException createNotFoundError() {
        String message = "Provider api key not found";
        log.info(message);
        return new NotFoundException(message,
                Response.status(Response.Status.NOT_FOUND).entity(new ErrorMessage(List.of(message))).build());
    }

}

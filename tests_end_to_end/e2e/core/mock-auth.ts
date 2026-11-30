/**
 * Endpoints of the mock OAuth2 token service + bearer-validating gateway
 * (services/mock-token-auth/), which Playwright's webServer spawns for the run.
 *
 * Two views of the same service, because the test process and the Opik backend
 * may live on different network planes:
 *  - `mockAuthBaseUrl`           — as reached from THIS process (specs poking /stats, /revoke).
 *  - `mockAuthBaseUrlForBackend` — as reached from the OPIK BACKEND, which is what goes into
 *    the provider config (token URL, base URL). Locally the backend is a host process, so the
 *    default is the same localhost; when the backend runs inside docker-compose, set
 *    MOCK_AUTH_URL_FOR_BACKEND=http://host.docker.internal:9878 (and make sure the backend
 *    runs with LLM_PROVIDER_TOKEN_AUTH_DESTINATION_GUARD=relaxed, as the E2E workflows start it).
 */
import { loadEnvConfig } from '../config/env.config';
import { AuthConfigCheckError, checkProviderAuthConfig } from './provider-keys';

export const MOCK_AUTH_PORT = parseInt(process.env.MOCK_AUTH_PORT ?? '9878', 10);

export const mockAuthBaseUrl =
  process.env.MOCK_AUTH_URL || `http://localhost:${MOCK_AUTH_PORT}`;

// Treat an empty value as unset: CI passes this conditionally, and a `${{ ... || '' }}`
// expression yields "" rather than omitting the variable.
export const mockAuthBaseUrlForBackend =
  process.env.MOCK_AUTH_URL_FOR_BACKEND || mockAuthBaseUrl;

/** Fixed identities the mock accepts (see mock_token_auth_service.py). */
export const MOCK_AUTH_CLIENT_ID = 'opik-test';
export const MOCK_AUTH_CLIENT_SECRET = 'opik-secret';
export const MOCK_AUTH_SA_USERNAME = 'opik-service-account';
export const MOCK_AUTH_SA_PASSWORD = 'opik-sa-password'; // betterleaks:allow — fixed credential of the local mock service
/** The bearer the mock gateway accepts without a token fetch (STATIC_API_KEY in the service). */
export const MOCK_STATIC_API_KEY = 'mock-static-key';

export const mockTokenUrlForBackend = `${mockAuthBaseUrlForBackend}/oauth/token`;
/** Replies with the bare token as text/plain and no lifetime (SA_USERNAME/SA_PASSWORD in the service). */
export const mockServiceAccountTokenUrlForBackend = `${mockAuthBaseUrlForBackend}/service-account/token`;
export const mockGatewayUrlForBackend = `${mockAuthBaseUrlForBackend}/v1`;

/**
 * Counter map from /stats. Global outcome counters (chat_request, tokens_issued,
 * chat_ok, chat_refused_unknown, ...) plus model-scoped variants
 * (`chat_request:<model>`, `chat_ok:<model>`) so parallel specs can assert on their
 * own traffic via unique model names.
 */
export type MockAuthStats = Record<string, number>;

export async function mockAuthStats(): Promise<MockAuthStats> {
  const response = await fetch(`${mockAuthBaseUrl}/stats`);
  if (!response.ok) throw new Error(`mock-auth /stats returned ${response.status}`);
  return (await response.json()) as MockAuthStats;
}

/**
 * How many chat requests the gateway has received for one model, counted before any
 * outcome branch.
 *
 * The number of ATTEMPTS is the only place a retry decision is observable: a retried
 * evaluation writes the same single "Sending … to LLM" line to the rule log as one that
 * gave up immediately, so counting log lines cannot tell the two apart.
 */
export function mockAuthChatRequests(stats: MockAuthStats, modelName: string): number {
  return stats[`chat_request:${modelName}`] ?? 0;
}

export async function mockAuthRevokeAll(): Promise<void> {
  const response = await fetch(`${mockAuthBaseUrl}/revoke`, { method: 'POST' });
  if (!response.ok) throw new Error(`mock-auth /revoke returned ${response.status}`);
}

/**
 * The error-body shape the gateway answers a forced status with.
 *
 * The backend keeps a provider's own message only when the envelope names an error the
 * provider documents (`ProviderErrorMessageValidator.DocumentedErrors`), and replaces it
 * with a generic line otherwise — so which of these two a gateway answers decides what a
 * user has to debug with, and the two must be drivable separately.
 *
 *  - `documented` — `{"error": {"type": "invalid_request_error", "message": …}}`, the
 *    shape OpenAI, Azure OpenAI and APIM-style gateways use. The message survives.
 *  - `bare` — `{"message": …, "status": …}` with no `error` key, which is a very common
 *    gateway shape (GitHub's API among them). The backend cannot parse it as a provider
 *    envelope at all, so only the wire status survives.
 */
export type MockAuthErrorEnvelope = 'documented' | 'bare';

export interface MockAuthForcedError {
  /** Body shape. Omit to keep the gateway's legacy undocumented body. */
  envelope?: MockAuthErrorEnvelope;
  /** The text the body carries. Omit for the gateway's own default line. */
  message?: string;
}

/**
 * Make the gateway answer `status` for every chat request naming `modelName`.
 *
 * Scoped to a model rather than the process so one provider can serve several statuses
 * at once — which is what lets a spec compare two classifications over a single trace,
 * with the rule shape held constant. `error` additionally picks the body SHAPE and text;
 * omitting it leaves the gateway's pre-existing body untouched.
 *
 * Prefer `providerKeys.forceChatStatus`, which registers the reset for teardown.
 */
export async function mockAuthForceChatStatus(
  modelName: string,
  status: number,
  error: MockAuthForcedError = {},
): Promise<void> {
  await postChatStatus({ model: modelName, status, ...error });
}

/** Drops a forced status, so the model is served normally again. */
export async function mockAuthClearChatStatus(modelName: string): Promise<void> {
  await postChatStatus({ model: modelName });
}

async function postChatStatus(body: {
  model: string;
  status?: number;
  envelope?: MockAuthErrorEnvelope;
  message?: string;
}): Promise<void> {
  const response = await fetch(`${mockAuthBaseUrl}/chat-status`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
  if (!response.ok) {
    throw new Error(`mock-auth /chat-status returned ${response.status}: ${await response.text()}`);
  }
}

const AUTH_CONFIG_TEST_PATH = '/auth-config/test';

/**
 * Backend wordings for "the destination was never successfully contacted"
 * (AuthTokenProvider): an IOException on send, and a refusal by the SSRF destination guard.
 * Deliberately narrow — "token fetch failed with status" (rejected credentials) and the
 * non-JSON/missing-field replies share the 400 but indicate a broken mock, not a topology gap.
 */
const UNREACHABLE_PATTERNS = [/could not reach/i, /destination/i];

/**
 * Whether the OPIK BACKEND can fetch a token from the mock service — not whether THIS process
 * can reach it. The two differ whenever the backend runs in docker-compose while the mock runs
 * on the host: the default `localhost:9878` then resolves to the container's own loopback, so
 * every token fetch fails and these specs die on an opaque missing success toast. Probing the
 * backend's own test-connection endpoint (which performs the fetch server-side) turns that into
 * a skip that names the cause.
 *
 * Skips a remote deployment outright: the mock is bound to the test runner, so only an `oss`
 * (local) backend can ever reach it. Beyond that, two probe outcomes are a skip — the
 * deployment lacks the endpoint, or the backend cannot reach the destination. Everything
 * else — auth, permissions, rejected credentials, a malformed reply — is a real problem this
 * suite must not hide behind a green run, so it propagates and fails the setup. Resolves to
 * null when the backend CAN reach the mock.
 *
 * Cached: the answer is a property of the deployment, and every spec in the area asks.
 */
let mockAuthGate: Promise<string | null> | undefined;

export function mockAuthSkipReason(): Promise<string | null> {
  mockAuthGate ??= (async () => {
    // The mock runs on the test runner, so only a backend on that same host can reach it.
    // A remote deployment never can — that is a property of the topology, not a
    // misconfiguration to diagnose, so say so instead of probing an endpoint that cannot pass.
    const { deployment } = loadEnvConfig();
    if (deployment !== 'oss') {
      return `dynamic token auth needs a backend that can reach the host-run mock token service; the ${deployment} deployment cannot`;
    }

    try {
      // A bare auth_config needs no stored provider: the backend runs the token fetch and
      // answers 200 with the lifetime when the URL is reachable.
      await checkProviderAuthConfig({
        token_url: mockTokenUrlForBackend,
        send_as: 'basic',
        credentials: [
          { key: 'grant_type', value: 'client_credentials', secret: false },
          { key: 'client_id', value: MOCK_AUTH_CLIENT_ID, secret: false },
          { key: 'client_secret', value: MOCK_AUTH_CLIENT_SECRET, secret: true },
        ],
      });
      return null;
    } catch (err) {
      if (!(err instanceof AuthConfigCheckError)) throw err;

      // No endpoint: the deployment predates dynamic token auth (OPIK-7940), so there is
      // nothing here to test.
      if (err.status === 404) {
        return `deployment has no ${AUTH_CONFIG_TEST_PATH} endpoint, so dynamic token auth is unavailable`;
      }

      // 400 covers every fetch failure, so match the two the backend words distinctly: an
      // unreachable destination, and one refused by the SSRF guard. Rejected credentials or a
      // malformed reply share the status but mean the mock itself is broken — never skip those.
      if (err.status === 400 && UNREACHABLE_PATTERNS.some((re) => re.test(err.body))) {
        return (
          `the Opik backend cannot fetch a token from ${mockTokenUrlForBackend}: ${err.body} ` +
          '— if the backend runs in docker-compose, set MOCK_AUTH_URL_FOR_BACKEND to a ' +
          'host-reachable address (CI uses http://172.17.0.1:9878).'
        );
      }

      throw err;
    }
  })();
  return mockAuthGate;
}

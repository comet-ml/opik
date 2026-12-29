# The Opik URL the unit conftest points the client at. Nothing listens on port
# 9 here, so a request that gets past the mocks is refused instead of reaching
# an Opik server. The REST client retries a refused connection with backoff, so
# a unit test that reaches it is slow: stub the client in that test.
UNREACHABLE_OPIK_URL = "http://127.0.0.1:9/api"

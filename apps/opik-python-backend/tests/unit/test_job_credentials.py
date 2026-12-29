"""Tests for the encrypted Opik API key carried by Optimization Studio job messages."""

import base64
import logging
import os
from unittest.mock import MagicMock, patch

import pytest
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from opik_backend import job_credentials
from opik_backend.executor_isolated import IsolatedSubprocessExecutor
from opik_backend.job_credentials import (
    ENCRYPTED_FIELD,
    KEY_ENV,
    LEGACY_FIELD,
    PREVIOUS_KEY_ENV,
    JobCredentialError,
    associated_data,
    decrypt,
    resolve_opik_api_key,
    take_keys_from_environment,
    without_credentials,
)

OPTIMIZATION_ID = "0193b5c2-7f1e-7a3b-9c4d-5e6f7a8b9c0d"
WORKSPACE_ID = "0190a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b"
API_KEY = "fixture-api-key"

# Produced by javax.crypto AES/GCM/NoPadding (128-bit tag) on JDK 25, with the key bytes 0..31, the IV
# bytes 0xA0..0xAB and the associated data of OPTIMIZATION_ID and WORKSPACE_ID. opik-backend's
# OptimizationJobCredentialEncryptorTest asserts that its encryptor produces this exact token from the same inputs.
JAVA_FIXTURE_KEY = base64.b64encode(bytes(range(32))).decode()
JAVA_FIXTURE_TOKEN = "v1:oKGio6SlpqeoqaqrgHEEWTC5Z5IDFe7+bB+5T89/PLgUMXXgp4pBWK3uow=="


def _new_key() -> str:
    return base64.b64encode(os.urandom(32)).decode()


def _encrypt(key_b64: str, plaintext: str, aad: bytes) -> str:
    iv = os.urandom(12)
    sealed = AESGCM(base64.b64decode(key_b64)).encrypt(iv, plaintext.encode(), aad)
    return "v1:" + base64.b64encode(iv + sealed).decode()


def _message(**extra):
    return {
        "optimization_id": OPTIMIZATION_ID,
        "workspace_id": WORKSPACE_ID,
        "workspace_name": "default",
        "config": {"dataset_name": "ds"},
        **extra,
    }


@pytest.fixture(autouse=True)
def _no_keys(monkeypatch):
    monkeypatch.delenv(KEY_ENV, raising=False)
    monkeypatch.delenv(PREVIOUS_KEY_ENV, raising=False)
    monkeypatch.setattr(job_credentials, "_taken_keys", None)


class TestDecrypt:
    def test_decrypts_java_fixture(self, monkeypatch):
        monkeypatch.setenv(KEY_ENV, JAVA_FIXTURE_KEY)

        assert decrypt(JAVA_FIXTURE_TOKEN, associated_data(OPTIMIZATION_ID, WORKSPACE_ID)) == API_KEY

    @pytest.mark.parametrize(
        "optimization_id, workspace_id",
        [
            ("0193b5c2-7f1e-7a3b-9c4d-000000000000", WORKSPACE_ID),
            (OPTIMIZATION_ID, "0190a1b2-c3d4-7e5f-8a9b-000000000000"),
        ],
    )
    def test_rejects_token_moved_to_another_job(self, monkeypatch, optimization_id, workspace_id):
        monkeypatch.setenv(KEY_ENV, JAVA_FIXTURE_KEY)

        with pytest.raises(JobCredentialError):
            decrypt(JAVA_FIXTURE_TOKEN, associated_data(optimization_id, workspace_id))

    def test_rejects_tampered_token(self, monkeypatch):
        monkeypatch.setenv(KEY_ENV, JAVA_FIXTURE_KEY)
        blob = bytearray(base64.b64decode(JAVA_FIXTURE_TOKEN[3:]))
        blob[-1] ^= 0x01
        tampered = "v1:" + base64.b64encode(bytes(blob)).decode()

        with pytest.raises(JobCredentialError):
            decrypt(tampered, associated_data(OPTIMIZATION_ID, WORKSPACE_ID))

    def test_falls_back_to_previous_key(self, monkeypatch):
        monkeypatch.setenv(KEY_ENV, _new_key())
        monkeypatch.setenv(PREVIOUS_KEY_ENV, JAVA_FIXTURE_KEY)

        assert decrypt(JAVA_FIXTURE_TOKEN, associated_data(OPTIMIZATION_ID, WORKSPACE_ID)) == API_KEY

    def test_rejects_unknown_key(self, monkeypatch):
        monkeypatch.setenv(KEY_ENV, _new_key())

        with pytest.raises(JobCredentialError):
            decrypt(JAVA_FIXTURE_TOKEN, associated_data(OPTIMIZATION_ID, WORKSPACE_ID))

    def test_requires_configured_key(self):
        with pytest.raises(JobCredentialError, match=KEY_ENV):
            decrypt(JAVA_FIXTURE_TOKEN, associated_data(OPTIMIZATION_ID, WORKSPACE_ID))

    @pytest.mark.parametrize(
        "key", ["not base64!", base64.b64encode(b"too short").decode()]
    )
    def test_rejects_invalid_key(self, monkeypatch, key):
        monkeypatch.setenv(KEY_ENV, key)

        with pytest.raises(JobCredentialError) as raised:
            decrypt(JAVA_FIXTURE_TOKEN, associated_data(OPTIMIZATION_ID, WORKSPACE_ID))
        assert key not in str(raised.value)

    @pytest.mark.parametrize(
        "token", ["v2:AAAA", "oKGio6SlpqeoqaqrgHEE", "v1:not base64!", "v1:AAAA", None]
    )
    def test_rejects_malformed_token(self, monkeypatch, token):
        monkeypatch.setenv(KEY_ENV, JAVA_FIXTURE_KEY)

        with pytest.raises(JobCredentialError):
            decrypt(token, associated_data(OPTIMIZATION_ID, WORKSPACE_ID))


class TestResolveOpikApiKey:
    def test_prefers_encrypted_field(self, monkeypatch):
        monkeypatch.setenv(KEY_ENV, JAVA_FIXTURE_KEY)
        message = _message(**{ENCRYPTED_FIELD: JAVA_FIXTURE_TOKEN, LEGACY_FIELD: "legacy-key"})

        assert resolve_opik_api_key(message) == API_KEY

    def test_reads_legacy_field(self):
        assert resolve_opik_api_key(_message(**{LEGACY_FIELD: "legacy-key"})) == "legacy-key"

    @pytest.mark.parametrize("extra", [{}, {LEGACY_FIELD: None}, {ENCRYPTED_FIELD: ""}])
    def test_none_without_credential(self, extra):
        assert resolve_opik_api_key(_message(**extra)) is None

    def test_errors_never_carry_key_material(self, monkeypatch):
        key = _new_key()
        monkeypatch.setenv(KEY_ENV, key)
        token = _encrypt(key, API_KEY, associated_data("other", WORKSPACE_ID))

        with pytest.raises(JobCredentialError) as raised:
            resolve_opik_api_key(_message(**{ENCRYPTED_FIELD: token}))

        assert all(secret not in str(raised.value) for secret in (key, token, API_KEY))

    def test_without_credentials_drops_both_fields(self):
        message = _message(**{ENCRYPTED_FIELD: JAVA_FIXTURE_TOKEN, LEGACY_FIELD: "legacy-key"})

        stripped = without_credentials(message)

        assert stripped == _message()
        assert ENCRYPTED_FIELD in message


class TestKeysTakenFromEnvironment:
    def test_keys_leave_the_environment_and_still_decrypt(self, monkeypatch):
        monkeypatch.setenv(KEY_ENV, _new_key())
        monkeypatch.setenv(PREVIOUS_KEY_ENV, JAVA_FIXTURE_KEY)

        take_keys_from_environment()

        assert KEY_ENV not in os.environ
        assert PREVIOUS_KEY_ENV not in os.environ
        assert decrypt(JAVA_FIXTURE_TOKEN, associated_data(OPTIMIZATION_ID, WORKSPACE_ID)) == API_KEY

    def test_a_second_call_keeps_the_keys(self, monkeypatch):
        monkeypatch.setenv(KEY_ENV, JAVA_FIXTURE_KEY)

        take_keys_from_environment()
        take_keys_from_environment()

        assert decrypt(JAVA_FIXTURE_TOKEN, associated_data(OPTIMIZATION_ID, WORKSPACE_ID)) == API_KEY

    def test_create_app_takes_the_keys_first(self, monkeypatch):
        from opik_backend import create_app

        monkeypatch.setenv(KEY_ENV, JAVA_FIXTURE_KEY)
        monkeypatch.setenv("RQ_WORKER_ENABLED", "false")

        create_app(should_init_executor=False)

        assert KEY_ENV not in os.environ
        assert decrypt(JAVA_FIXTURE_TOKEN, associated_data(OPTIMIZATION_ID, WORKSPACE_ID)) == API_KEY


class TestCodeMetricWorker:
    def test_forked_worker_drops_the_keys(self, monkeypatch):
        from opik_backend import process_worker

        monkeypatch.setenv(KEY_ENV, JAVA_FIXTURE_KEY)
        take_keys_from_environment()
        # Keep the test process's own signal handlers and garbage collector as they are.
        monkeypatch.setattr(process_worker.signal, "signal", MagicMock())
        monkeypatch.setattr(process_worker.gc, "freeze", MagicMock())
        connection = MagicMock()
        connection.recv.return_value = None

        process_worker.worker_process_main(connection)

        assert job_credentials._taken_keys == {KEY_ENV: "", PREVIOUS_KEY_ENV: ""}
        with pytest.raises(JobCredentialError, match=KEY_ENV):
            decrypt(JAVA_FIXTURE_TOKEN, associated_data(OPTIMIZATION_ID, WORKSPACE_ID))


class TestSubprocessEnvironment:
    def test_worker_api_key_is_not_inherited(self, monkeypatch):
        monkeypatch.setenv("OPIK_API_KEY", "worker-key")

        executor = IsolatedSubprocessExecutor(timeout_secs=1)

        assert "OPIK_API_KEY" not in executor._prepare_environment({})
        assert executor._prepare_environment({"OPIK_API_KEY": API_KEY})["OPIK_API_KEY"] == API_KEY


class TestProcessOptimizerJob:
    def _run(self, message):
        from opik_backend.jobs import optimizer

        executor = MagicMock()
        executor._log_collectors = {}
        executor.execute.return_value = {"status": "success"}
        with patch.object(optimizer, "IsolatedSubprocessExecutor", return_value=executor), patch.object(
            optimizer, "create_optimization_log_collector"
        ), patch.object(optimizer, "CancellationHandle"):
            optimizer.process_optimizer_job(message)
        return executor.execute.call_args.kwargs

    def test_subprocess_gets_key_in_env_only(self, monkeypatch):
        monkeypatch.setenv(KEY_ENV, JAVA_FIXTURE_KEY)

        call = self._run(_message(**{ENCRYPTED_FIELD: JAVA_FIXTURE_TOKEN}))

        assert call["env_vars"]["OPIK_API_KEY"] == API_KEY
        assert ENCRYPTED_FIELD not in call["data"]
        assert LEGACY_FIELD not in call["data"]

    def test_legacy_job_still_runs(self):
        call = self._run(_message(**{LEGACY_FIELD: "legacy-key"}))

        assert call["env_vars"]["OPIK_API_KEY"] == "legacy-key"
        assert LEGACY_FIELD not in call["data"]

    def test_job_without_credential_never_inherits_worker_key(self, monkeypatch):
        monkeypatch.setenv("OPIK_API_KEY", "worker-key")

        call = self._run(_message())

        assert "OPIK_API_KEY" not in call["env_vars"]
        env = IsolatedSubprocessExecutor(timeout_secs=1)._prepare_environment(call["env_vars"])
        assert "OPIK_API_KEY" not in env

    def test_undecryptable_job_fails_without_running(self, monkeypatch, caplog):
        from opik_backend.jobs import optimizer

        monkeypatch.setenv(KEY_ENV, _new_key())
        with patch.object(optimizer, "IsolatedSubprocessExecutor") as executor_cls, patch.object(
            optimizer, "create_optimization_log_collector"
        ) as create_collector, caplog.at_level(logging.DEBUG):
            with pytest.raises(JobCredentialError):
                optimizer.process_optimizer_job(_message(**{ENCRYPTED_FIELD: JAVA_FIXTURE_TOKEN}))

        executor_cls.assert_not_called()
        create_collector.assert_called_once_with(workspace_id=WORKSPACE_ID, optimization_id=OPTIMIZATION_ID)
        collector = create_collector.return_value
        collector.emit.assert_called_once_with({"message": "[System] The job credential could not be read."})
        collector.close.assert_called_once()
        assert JAVA_FIXTURE_TOKEN not in caplog.text

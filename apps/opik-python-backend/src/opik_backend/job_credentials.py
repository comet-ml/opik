"""Decryption of the Opik API key carried by Optimization Studio job messages.

opik-backend encrypts the key with AES-256-GCM under a key shared only with this service:
``v1:`` + base64(96-bit IV || ciphertext || 128-bit tag), with the associated data
``<optimization_id>:<workspace_id>`` so a ciphertext only decrypts for the job it was written for.
The current key is tried first, then the previous one, so the key can rotate while jobs are queued.
"""

import base64
import binascii
import os
from typing import Any, Dict, List, Optional

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

ENCRYPTED_FIELD = "opik_api_key_enc"
# TODO(OPIK-9523): drop once queues hold no job written before opik-backend encrypted the field.
LEGACY_FIELD = "opik_api_key"

KEY_ENV = "OPIK_OPTIMIZER_JOB_CREDENTIAL_KEY"
PREVIOUS_KEY_ENV = "OPIK_OPTIMIZER_JOB_CREDENTIAL_PREVIOUS_KEY"
KEY_ENVS = (KEY_ENV, PREVIOUS_KEY_ENV)

_VERSION_PREFIX = "v1:"
_KEY_BYTES = 32
_IV_BYTES = 12
_TAG_BYTES = 16


# Set by take_keys_from_environment; until then the keys are read from the environment.
_taken_keys: Optional[Dict[str, str]] = None


class JobCredentialError(Exception):
    """The job credential can't be decrypted. Messages never include key material or payloads."""


def take_keys_from_environment() -> None:
    """Move the keys from os.environ into this process, so no process started later inherits them in its environment."""
    global _taken_keys
    if _taken_keys is not None:
        return
    _taken_keys = {name: os.environ.pop(name, "") for name in KEY_ENVS}


def forget_keys() -> None:
    """Drop the keys in a process forked from this one that never decrypts, such as a code-metric worker."""
    global _taken_keys
    _taken_keys = {name: "" for name in KEY_ENVS}


def associated_data(optimization_id: Any, workspace_id: Any) -> bytes:
    return f"{optimization_id}:{workspace_id}".encode("utf-8")


def _load_key(env_name: str) -> Optional[bytes]:
    raw = (os.getenv(env_name, "") if _taken_keys is None else _taken_keys[env_name]).strip()
    if not raw:
        return None
    try:
        key = base64.b64decode(raw, validate=True)
    except (binascii.Error, ValueError):
        raise JobCredentialError(f"{env_name} is not valid base64") from None
    if len(key) != _KEY_BYTES:
        raise JobCredentialError(f"{env_name} must decode to {_KEY_BYTES} bytes")
    return key


def _configured_keys() -> List[bytes]:
    return [key for key in (_load_key(KEY_ENV), _load_key(PREVIOUS_KEY_ENV)) if key]


def decrypt(token: str, aad: bytes) -> str:
    if not isinstance(token, str) or not token.startswith(_VERSION_PREFIX):
        raise JobCredentialError("Unsupported job credential format")
    try:
        blob = base64.b64decode(token[len(_VERSION_PREFIX):], validate=True)
    except (binascii.Error, ValueError):
        raise JobCredentialError("Malformed job credential") from None
    if len(blob) <= _IV_BYTES + _TAG_BYTES:
        raise JobCredentialError("Malformed job credential")

    keys = _configured_keys()
    if not keys:
        raise JobCredentialError(f"{KEY_ENV} is not configured")

    iv, ciphertext = blob[:_IV_BYTES], blob[_IV_BYTES:]
    for key in keys:
        try:
            return AESGCM(key).decrypt(iv, ciphertext, aad).decode("utf-8")
        except InvalidTag:
            continue
    raise JobCredentialError("Job credential failed to decrypt")


def resolve_opik_api_key(job_message: Dict[str, Any]) -> Optional[str]:
    token = job_message.get(ENCRYPTED_FIELD)
    if token:
        return decrypt(
            token,
            associated_data(job_message["optimization_id"], job_message["workspace_id"]),
        )
    return job_message.get(LEGACY_FIELD) or None


def without_credentials(job_message: Dict[str, Any]) -> Dict[str, Any]:
    return {
        key: value
        for key, value in job_message.items()
        if key not in (ENCRYPTED_FIELD, LEGACY_FIELD)
    }

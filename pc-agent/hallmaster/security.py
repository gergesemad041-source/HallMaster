"""Cryptographic PIN hashing and constant-time verification (salted SHA-256)."""

from __future__ import annotations

import hashlib
import hmac
import secrets
from typing import Any, Dict

PBKDF2_ITERATIONS = 120_000
SALT_BYTES = 16


def hash_pin(pin: str) -> Dict[str, Any]:
    """Hash a PIN using salted PBKDF2-HMAC-SHA256. Plaintext PIN is never stored."""
    if not isinstance(pin, str) or len(pin.strip()) < 4:
        raise ValueError("PIN must be at least 4 characters.")
    salt = secrets.token_bytes(SALT_BYTES)
    digest = hashlib.pbkdf2_hmac(
        "sha256",
        pin.encode("utf-8"),
        salt,
        PBKDF2_ITERATIONS,
    )
    return {
        "algorithm": "pbkdf2_sha256",
        "iterations": PBKDF2_ITERATIONS,
        "salt": salt.hex(),
        "hash": digest.hex(),
    }


def verify_pin(pin: str, stored: Any) -> bool:
    """Verify a candidate PIN against a stored salted SHA-256 hash object."""
    if not isinstance(pin, str) or not pin or not isinstance(stored, dict):
        return False
    salt_hex = stored.get("salt")
    expected_hex = stored.get("hash")
    algorithm = stored.get("algorithm", "pbkdf2_sha256")
    if not isinstance(salt_hex, str) or not isinstance(expected_hex, str):
        return False

    try:
        salt = bytes.fromhex(salt_hex)
        expected = bytes.fromhex(expected_hex)
    except ValueError:
        return False

    if algorithm == "pbkdf2_sha256":
        iterations = int(stored.get("iterations", PBKDF2_ITERATIONS))
        actual = hashlib.pbkdf2_hmac("sha256", pin.encode("utf-8"), salt, iterations)
        return hmac.compare_digest(actual, expected)
    if algorithm == "sha256":
        actual = hashlib.sha256(salt + b":" + pin.encode("utf-8")).digest()
        return hmac.compare_digest(actual, expected)
    return False


def generate_secret_token(num_bytes: int = 32) -> str:
    """Generate a URL-safe random token for local Service <-> Tray IPC authentication."""
    return secrets.token_hex(num_bytes)

"""EngineX Pro license keys: offline ECDSA P-256 (SHA-256) signatures.

Private key lives OUTSIDE the repo: %USERPROFILE%\\.enginex\\pro_private.pem
Public key (SPKI DER, base64) is embedded in app/src/main/java/com/subq/enginex/Pro.kt
(PUBLIC_KEY_SPKI_B64). Never commit the private key and never ship it in the APK.

Usage:
  uv run --with cryptography python tools/pro_keygen.py init
  uv run --with cryptography python tools/pro_keygen.py issue --order ORDER-123 --email buyer@example.com
  uv run --with cryptography python tools/pro_keygen.py verify EX1-...

Key format (one line, whitespace is ignored by the app):
  EX1-<base64url(payload)>.<base64url(DER ECDSA signature)>
  payload = "v1|<order>|<email>|<issued unix seconds>|enginex-pro"
"""

from __future__ import annotations

import argparse
import base64
import sys
import time
from pathlib import Path

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

PREFIX = "EX1-"
PRODUCT = "enginex-pro"
KEY_DIR = Path.home() / ".enginex"
PRIVATE_KEY = KEY_DIR / "pro_private.pem"


def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def b64url_decode(text: str) -> bytes:
    return base64.urlsafe_b64decode(text + "=" * (-len(text) % 4))


def load_private() -> ec.EllipticCurvePrivateKey:
    if not PRIVATE_KEY.exists():
        sys.exit(f"private key not found: {PRIVATE_KEY} — run: pro_keygen.py init")
    key = serialization.load_pem_private_key(PRIVATE_KEY.read_bytes(), password=None)
    if not isinstance(key, ec.EllipticCurvePrivateKey):
        sys.exit(f"{PRIVATE_KEY} is not an EC private key")
    return key


def public_key_b64(key: ec.EllipticCurvePrivateKey) -> str:
    der = key.public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo
    )
    return base64.b64encode(der).decode("ascii")


def cmd_init(_args: argparse.Namespace) -> None:
    if PRIVATE_KEY.exists():
        print(f"exists: {PRIVATE_KEY}")
    else:
        KEY_DIR.mkdir(parents=True, exist_ok=True)
        key = ec.generate_private_key(ec.SECP256R1())
        PRIVATE_KEY.write_bytes(
            key.private_bytes(
                serialization.Encoding.PEM,
                serialization.PrivateFormat.PKCS8,
                serialization.NoEncryption(),
            )
        )
        print(f"created: {PRIVATE_KEY}")
    key = load_private()
    print("PUBLIC_KEY_SPKI_B64=" + public_key_b64(key))


def cmd_issue(args: argparse.Namespace) -> None:
    order = args.order.strip()
    email = args.email.strip()
    if not order or not email:
        sys.exit("--order and --email are required")
    if "|" in order or "|" in email:
        sys.exit("order and email must not contain '|'")
    key = load_private()
    payload = f"v1|{order}|{email}|{int(time.time())}|{PRODUCT}".encode()
    signature = key.sign(payload, ec.ECDSA(hashes.SHA256()))
    print(f"{PREFIX}{b64url(payload)}.{b64url(signature)}")


def cmd_verify(args: argparse.Namespace) -> None:
    raw = "".join(args.key.split())
    if not raw.startswith(PREFIX):
        sys.exit("INVALID: missing EX1- prefix")
    body = raw[len(PREFIX) :]
    payload_b64, sep, sig_b64 = body.partition(".")
    if not sep or not payload_b64 or not sig_b64:
        sys.exit("INVALID: malformed key")
    try:
        payload = b64url_decode(payload_b64)
        signature = b64url_decode(sig_b64)
        load_private().public_key().verify(
            signature, payload, ec.ECDSA(hashes.SHA256())
        )
    except (ValueError, InvalidSignature) as exc:
        sys.exit(f"INVALID: {exc}")
    fields = payload.decode("utf-8").split("|")
    if len(fields) != 5 or fields[0] != "v1" or fields[4] != PRODUCT:
        sys.exit(f"INVALID: unexpected payload {fields!r}")
    print(f"OK order={fields[1]} email={fields[2]} issued={fields[3]}")


def main() -> None:
    parser = argparse.ArgumentParser(description="EngineX Pro license key tool")
    sub = parser.add_subparsers(dest="cmd", required=True)

    sub.add_parser("init", help="create private key (once) and print the public key")

    issue = sub.add_parser("issue", help="issue a license key after payment")
    issue.add_argument("--order", required=True, help="order/payment id")
    issue.add_argument("--email", required=True, help="buyer email")
    issue.add_argument("--count", type=int, default=1, help="how many keys to print")

    verify = sub.add_parser("verify", help="verify a license key")
    verify.add_argument("key")

    args = parser.parse_args()
    if args.cmd == "init":
        cmd_init(args)
    elif args.cmd == "issue":
        for _ in range(max(1, args.count)):
            cmd_issue(args)
    elif args.cmd == "verify":
        cmd_verify(args)


if __name__ == "__main__":
    main()

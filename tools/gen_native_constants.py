"""Print the XOR-masked C arrays for `app/src/main/cpp/license_core.c`.

Use this ONLY when rotating the license key pair or the signing certificate:
  1. `pro_keygen.py init` creates a new private key (delete or move the old
     `%USERPROFILE%\\.enginex\\pro_private.pem` first).
  2. `python tools/gen_native_constants.py <signer_sha256_hex>` (signer digest =
     SHA-256 of the release signing certificate; see `docs/MONETIZATION.md`).
  3. Replace the arrays between "Masked ECDSA" and "static int b64_value".
  4. Rebuild and re-issue keys: old keys stop working in the new APK.

Note: this prints secrets only in masked form, but the masks themselves make
the rotation reproducible; do not commit the private key.
"""

from __future__ import annotations

import argparse
import base64
import os
from pathlib import Path

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec

PRIVATE_KEY = Path.home() / ".enginex" / "pro_private.pem"


def arr(name: str, data: bytes | list[int]) -> str:
    body = ", ".join(f"0x{b:02x}" for b in data)
    return f"static const uint8_t {name}[{len(data)}] = {{\n    {body},\n}};"


def enc_str(s: str, mx: bytes) -> list[int]:
    return [ord(ch) ^ mx[i & 31] ^ 0x5A ^ ((i * 7) & 0xFF) for i, ch in enumerate(s)]


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("signer_sha256_hex", help="SHA-256 of the release certificate")
    args = ap.parse_args()
    digest = bytes.fromhex(args.signer_sha256_hex)
    if len(digest) != 32:
        raise SystemExit("signer digest must be 32 bytes (64 hex chars)")

    key = serialization.load_pem_private_key(PRIVATE_KEY.read_bytes(), password=None)
    if not isinstance(key, ec.EllipticCurvePrivateKey):
        raise SystemExit("private key must be EC")
    nums = key.public_key().public_numbers()
    x = nums.x.to_bytes(32, "big")
    y = nums.y.to_bytes(32, "big")

    mx = os.urandom(32)
    my = os.urandom(32)
    x_plain = bytes(a ^ b for a, b in zip(x, mx))
    y_plain = bytes(a ^ b for a, b in zip(y, my))
    dg_mask = bytes(d ^ mx[i] ^ my[(i * 3 + 5) & 31] for i, d in enumerate(digest))

    print(arr("X_PLAIN", x_plain))
    print(arr("Y_PLAIN", y_plain))
    print(arr("MASK_X", mx))
    print(arr("MASK_Y", my))
    print(arr("DIGEST_MASK", dg_mask))
    print(arr("PREFIX_ENC", enc_str("EX1-", mx)))
    print(arr("VER_ENC", enc_str("v1", mx)))
    print(arr("PRODUCT_ENC", enc_str("enginex-pro", mx)))
    print()
    print("#define S_MASK(i) ((uint8_t)(MASK_X[(i) & 31] ^ 0x5a ^ (((i) * 7) & 0xff)))")
    print()
    print(
        "SPKI_B64="
        + base64.b64encode(
            key.public_key().public_bytes(
                serialization.Encoding.DER,
                serialization.PublicFormat.SubjectPublicKeyInfo,
            )
        ).decode()
    )


if __name__ == "__main__":
    main()

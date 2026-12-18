/*
 * EngineX Pro offline license core (pure C, no JNI/Android deps).
 *
 * Key format: EX1-<base64url(payload)>.<base64url(DER ECDSA signature)>
 * payload:    "v1|<order>|<email>|<issued unix seconds>|enginex-pro"
 * Signature:  ECDSA P-256 / SHA-256 by the seller's private key.
 * The public key and the expected APK signing-cert SHA-256 are embedded
 * below XOR-masked; verification runs natively (micro-ecc + SHA-256).
 */
#include "license_core.h"

#include <string.h>

#include "sha256.h"
#include "uECC.h"

#define EX_MAX_KEY 512
#define EX_MAX_PAYLOAD 384

/* Masked ECDSA P-256 public key (X || Y), see generator in docs/MONETIZATION.md. */
static const uint8_t X_PLAIN[32] = {
    0x82, 0x56, 0xd2, 0x05, 0x96, 0xec, 0xfb, 0xcd, 0x88, 0x77, 0x4a, 0xbd, 0x94, 0x61, 0x82, 0xff,
    0x98, 0x4c, 0x5b, 0x46, 0x44, 0x6b, 0xfb, 0x2e, 0xe0, 0xdc, 0x96, 0x06, 0x2b, 0x5b, 0xfa, 0x67,
};
static const uint8_t Y_PLAIN[32] = {
    0xa8, 0x3a, 0x4a, 0x41, 0x74, 0x18, 0x80, 0xef, 0x44, 0x70, 0x5f, 0xf7, 0x1b, 0x23, 0xc3, 0xc4,
    0x21, 0x91, 0xf0, 0xa8, 0xe7, 0xf2, 0x2a, 0x9d, 0x1e, 0x8f, 0x71, 0xfc, 0xb0, 0xa6, 0xd1, 0xd9,
};
static const uint8_t MASK_X[32] = {
    0x4b, 0xfe, 0xe0, 0xd8, 0xa6, 0x1e, 0xa3, 0x89, 0xf1, 0x2c, 0x3a, 0xdf, 0x2a, 0x72, 0x39, 0xaf,
    0xfd, 0xfa, 0xd8, 0x6d, 0xfd, 0x57, 0xd8, 0x7b, 0xe0, 0x02, 0x1c, 0x5b, 0xae, 0x7b, 0x6b, 0xc9,
};
static const uint8_t MASK_Y[32] = {
    0x09, 0xa8, 0x6d, 0x7a, 0x7e, 0x5d, 0x70, 0xc7, 0xfe, 0x94, 0x7e, 0x16, 0x90, 0x41, 0x96, 0xc7,
    0xf6, 0x7e, 0xf1, 0x0e, 0x1d, 0xf2, 0x41, 0x01, 0xfd, 0x1f, 0x2a, 0x1d, 0xf5, 0xfe, 0xd1, 0xcd,
};

/* Masked SHA-256 of the release signing certificate (binds Pro to our APK signature). */
static const uint8_t DIGEST_MASK[32] = {
    0x37, 0xef, 0x03, 0xfa, 0x1f, 0x74, 0xf4, 0x38, 0xd0, 0xc2, 0x70, 0x45, 0x4f, 0x93, 0x46, 0x0b,
    0xad, 0x8c, 0x97, 0x23, 0xcb, 0xe7, 0x82, 0x76, 0x12, 0x99, 0x7c, 0xe5, 0x1f, 0x78, 0xa4, 0x5e,
};

#define S_MASK(i) ((uint8_t)(MASK_X[(i) & 31] ^ 0x5a ^ (((i) * 7) & 0xff)))

static const uint8_t PREFIX_ENC[4] = {0x54, 0xfb, 0x85, 0xba};       /* "EX1-" */
static const uint8_t VER_ENC[2] = {0x67, 0x92};                       /* "v1" */
static const uint8_t PRODUCT_ENC[11] = {
    0x74, 0xcd, 0xd3, 0xfe, 0x8e, 0x02, 0xab, 0xcf, 0xe3, 0x3b, 0x49, /* "enginex-pro" */
};

static int b64_value(int c) {
    if (c >= 'A' && c <= 'Z') return c - 'A';
    if (c >= 'a' && c <= 'z') return c - 'a' + 26;
    if (c >= '0' && c <= '9') return c - '0' + 52;
    if (c == '-') return 62;
    if (c == '_') return 63;
    return -1;
}

static int b64url_decode(const char *s, size_t n, uint8_t *out, size_t cap, size_t *out_len) {
    if (n == 0 || (n & 3) == 1) return 0;
    size_t o = 0;
    unsigned acc = 0;
    int bits = 0;
    for (size_t i = 0; i < n; i++) {
        int v = b64_value((unsigned char)s[i]);
        if (v < 0) return 0;
        acc = (acc << 6) | (unsigned)v;
        bits += 6;
        if (bits >= 8) {
            bits -= 8;
            if (o >= cap) return 0;
            out[o++] = (uint8_t)((acc >> bits) & 0xff);
        }
    }
    if (bits > 0 && (acc & ((1u << bits) - 1u)) != 0) return 0;
    *out_len = o;
    return 1;
}

static int bytes_eq_enc(const uint8_t *buf, size_t n, const uint8_t *enc, size_t enc_len) {
    if (n != enc_len) return 0;
    uint8_t diff = 0;
    for (size_t i = 0; i < n; i++) diff |= (uint8_t)(buf[i] ^ (enc[i] ^ S_MASK(i)));
    return diff == 0;
}

/* Validates "v1|<order>|<email>|<digits>|<product>" and splits field bounds. */
static int validate_payload(const uint8_t *p, size_t n) {
    if (n < 16) return 0;
    size_t sep[4];
    size_t pos = 0;
    for (int f = 0; f < 4; f++) {
        size_t i = pos;
        while (i < n && p[i] != '|') i++;
        if (i >= n) return 0; /* fewer than 5 fields */
        sep[f] = i;
        pos = i + 1;
    }
    if (memchr(p + pos, '|', n - pos) != NULL) return 0; /* more than 5 fields */

    /* f0: version */
    if (!bytes_eq_enc(p, sep[0], VER_ENC, sizeof(VER_ENC))) return 0;
    /* f1: order id (1..64) */
    size_t l1 = sep[1] - sep[0] - 1;
    if (l1 == 0 || l1 > 64) return 0;
    /* f2: email (3..128) */
    size_t l2 = sep[2] - sep[1] - 1;
    if (l2 < 3 || l2 > 128) return 0;
    /* f3: unix seconds, digits only, 1..12 chars */
    size_t l3 = sep[3] - sep[2] - 1;
    if (l3 == 0 || l3 > 12) return 0;
    for (size_t i = sep[2] + 1; i < sep[3]; i++) {
        if (p[i] < '0' || p[i] > '9') return 0;
    }
    /* f4: product */
    if (!bytes_eq_enc(p + sep[3] + 1, n - sep[3] - 1, PRODUCT_ENC, sizeof(PRODUCT_ENC))) {
        return 0;
    }
    return 1;
}

/* DER ECDSA signature (SEQUENCE { r INTEGER, s INTEGER }) -> 64-byte r || s. */
static int der_to_rs(const uint8_t *d, size_t n, uint8_t rs[64]) {
    size_t i = 0;
    if (n < 8 || d[i++] != 0x30) return 0;
    size_t seq_len = 0;
    if (d[i] < 0x80) {
        seq_len = d[i++];
    } else {
        size_t k = d[i++] & 0x7f;
        if (k == 0 || k > 2 || i + k > n) return 0;
        while (k--) seq_len = (seq_len << 8) | d[i++];
    }
    if (i + seq_len != n) return 0;
    for (int part = 0; part < 2; part++) {
        if (i + 2 > n || d[i++] != 0x02) return 0;
        size_t l = d[i++];
        if (l & 0x80) return 0;
        if (l == 0 || l > 33 || i + l > n) return 0;
        const uint8_t *v = d + i;
        i += l;
        while (l > 1 && v[0] == 0x00) {
            v++;
            l--;
        }
        if (l > 32) return 0;
        uint8_t *dst = rs + part * 32;
        memset(dst, 0, 32);
        memcpy(dst + 32 - l, v, l);
    }
    return i == n;
}

static void build_public_key(uint8_t pub[64]) {
    for (int i = 0; i < 32; i++) {
        pub[i] = X_PLAIN[i] ^ MASK_X[i];
        pub[32 + i] = Y_PLAIN[i] ^ MASK_Y[i];
    }
}

int ex_license_verify(const char *key, size_t len) {
    if (!key || len < 12 || len > EX_MAX_KEY) return 0;

    /* Prefix check against obfuscated "EX1-". */
    for (size_t i = 0; i < 4; i++) {
        if ((uint8_t)key[i] != (uint8_t)(PREFIX_ENC[i] ^ S_MASK(i))) return 0;
    }

    const char *body = key + 4;
    size_t body_len = len - 4;
    const char *dot = (const char *)memchr(body, '.', body_len);
    if (!dot) return 0;
    size_t pay_b64_len = (size_t)(dot - body);
    size_t sig_b64_len = body_len - pay_b64_len - 1;
    if (pay_b64_len < 8 || sig_b64_len < 80) return 0;

    uint8_t payload[EX_MAX_PAYLOAD];
    size_t payload_len = 0;
    if (!b64url_decode(body, pay_b64_len, payload, sizeof(payload), &payload_len)) return 0;

    uint8_t der[128];
    size_t der_len = 0;
    if (!b64url_decode(dot + 1, sig_b64_len, der, sizeof(der), &der_len)) return 0;

    uint8_t rs[64];
    if (!der_to_rs(der, der_len, rs)) return 0;
    if (!validate_payload(payload, payload_len)) return 0;

    uint8_t hash[32];
    ex_sha256(payload, payload_len, hash);

    uint8_t pub[64];
    build_public_key(pub);
    return uECC_verify(pub, hash, 32, rs, uECC_secp256r1()) == 1;
}

int ex_signer_verify(const char *hex_digest) {
    if (!hex_digest || strlen(hex_digest) != 64) return 0;
    uint8_t expected[32];
    for (int i = 0; i < 32; i++) {
        expected[i] = DIGEST_MASK[i] ^ MASK_X[i] ^ MASK_Y[(i * 3 + 5) & 31];
    }
    uint8_t diff = 0;
    for (int i = 0; i < 32; i++) {
        int hi = hex_digest[i * 2];
        int lo = hex_digest[i * 2 + 1];
        int h = (hi >= '0' && hi <= '9') ? hi - '0' :
                (hi >= 'a' && hi <= 'f') ? hi - 'a' + 10 :
                (hi >= 'A' && hi <= 'F') ? hi - 'A' + 10 : -1;
        int l = (lo >= '0' && lo <= '9') ? lo - '0' :
                (lo >= 'a' && lo <= 'f') ? lo - 'a' + 10 :
                (lo >= 'A' && lo <= 'F') ? lo - 'A' + 10 : -1;
        if (h < 0 || l < 0) return 0;
        diff |= (uint8_t)(expected[i] ^ (uint8_t)((h << 4) | l));
    }
    return diff == 0;
}

/* Compact SHA-256 (FIPS 180-4). Written for EngineX license verification. */
#ifndef EX_SHA256_H
#define EX_SHA256_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

void ex_sha256(const uint8_t *data, size_t len, uint8_t out[32]);

#ifdef __cplusplus
}
#endif

#endif /* EX_SHA256_H */

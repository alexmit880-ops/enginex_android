#ifndef EX_LICENSE_CORE_H
#define EX_LICENSE_CORE_H

#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

int ex_license_verify(const char *key, size_t len);
int ex_signer_verify(const char *hex_digest);

#ifdef __cplusplus
}
#endif

#endif /* EX_LICENSE_CORE_H */

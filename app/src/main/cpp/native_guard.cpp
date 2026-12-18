/*
 * JNI bridge for native EngineX Pro checks (libexguard.so).
 * Java: com.subq.enginex.Pro.nativeVerifyLicense(key, signerSha256Hex) -> boolean
 */
#include <jni.h>

#include <cstring>
#include <string>

#include "license_core.h"

extern "C" __attribute__((visibility("default"))) jboolean
Java_com_subq_enginex_Pro_nativeVerifyLicense(
    JNIEnv *env, jclass /*clazz*/, jstring key, jstring signer_hex) {
    if (key == nullptr || signer_hex == nullptr) return JNI_FALSE;

    const char *k = env->GetStringUTFChars(key, nullptr);
    if (k == nullptr) return JNI_FALSE;
    const char *s = env->GetStringUTFChars(signer_hex, nullptr);
    if (s == nullptr) {
        env->ReleaseStringUTFChars(key, k);
        return JNI_FALSE;
    }

    jboolean ok = JNI_FALSE;
    const size_t klen = std::strlen(k);
    if (ex_signer_verify(s) && ex_license_verify(k, klen)) {
        ok = JNI_TRUE;
    }

    env->ReleaseStringUTFChars(key, k);
    env->ReleaseStringUTFChars(signer_hex, s);
    return ok;
}

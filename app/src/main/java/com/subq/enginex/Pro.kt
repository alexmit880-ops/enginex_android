package com.subq.enginex

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

/**
 * EngineX Pro — офлайн-лицензия без сервера.
 *
 * Ключ подписан ECDSA P-256 (SHA-256) приватным ключом продавца, который
 * хранится ВНЕ репозитория (`%USERPROFILE%\.enginex\pro_private.pem`,
 * инструмент `tools/pro_keygen.py`). Формат:
 * `EX1-<base64url(payload)>.<base64url(DER-подпись)>`,
 * payload: `v1|<order>|<email>|<issued unix seconds>|enginex-pro`.
 *
 * Продакшн-проверка (`current`/`activate`) идёт через нативный слой
 * `libexguard.so` (C++/JNI): SHA-256 + micro-ecc ECDSA verify, разбор payload,
 * публичный ключ и SHA-256 сертификата подписи APK зашиты в нативной части
 * в обфусцированном виде. Ключ привязан к подписи APK: пересобранный/подписанный
 * чужим ключом APK лицензию не примет.
 *
 * `verifyWith()` — чистая Kotlin-проверка формата для юнит-тестов (в рантайме
 * приложения не используется).
 */
object Pro {
    const val PRICE_LABEL = "499 ₽"

    /**
     * Ссылка на оплату EngineX Pro (Boosty: разовый пост-продукт, ручная выдача ключа).
     */
    const val CHECKOUT_URL = "https://boosty.to/enginex/posts/6a714b37-899b-4051-9745-3082f2a9e172"

    private const val TAG = "ExPro"
    private const val PREFS = "enginex"
    private const val PREFS_KEY = "ex_lic"
    private const val NATIVE_LIB = "exguard"

    data class License(
        val orderId: String,
        val email: String,
        val issuedAtSec: Long,
        val product: String,
    )

    fun isPro(context: Context): Boolean = current(context) != null

    /** Действующая лицензия из prefs или null, если ключа нет/он не прошёл проверку. */
    fun current(context: Context): License? {
        val raw = prefs(context).getString(PREFS_KEY, null) ?: return null
        val lic = verifyForApp(context, raw)
        if (lic == null) Log.w(TAG, "stored license rejected")
        return lic
    }

    /** Проверяет и сохраняет ключ. Возвращает лицензию или null, если ключ неверный. */
    fun activate(context: Context, input: String): License? {
        val lic = verifyForApp(context, input) ?: return null
        prefs(context).edit().putString(PREFS_KEY, normalize(input)).apply()
        Log.i(TAG, "Pro activated: order=${lic.orderId}")
        return lic
    }

    fun deactivate(context: Context) {
        prefs(context).edit().remove(PREFS_KEY).apply()
        Log.i(TAG, "Pro deactivated")
    }

    private const val PREFS_KEY_VIDEO_WARN = "aa_video_warned"

    /** Видел ли пользователь первое предупреждение о видео в машине. */
    fun videoWarningSeen(context: Context): Boolean =
        prefs(context).getBoolean(PREFS_KEY_VIDEO_WARN, false)

    fun markVideoWarningSeen(context: Context) {
        prefs(context).edit().putBoolean(PREFS_KEY_VIDEO_WARN, true).apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Ключ приходит одной строкой, но при копировании из письма может ломаться переносами. */
    internal fun normalize(input: String): String = input.filterNot { it.isWhitespace() }

    /**
     * Продакшн-проверка: подпись, payload и привязка к сертификату APK проверяются
     * в нативном коде. Без нативной проверки доступ закрыт (fail closed).
     */
    private fun verifyForApp(context: Context, input: String): License? {
        val key = normalize(input)
        if (!nativeCheck(key, signerDigestHex(context))) return null
        return parseApproved(key)
    }

    private fun nativeCheck(key: String, signerHex: String): Boolean = try {
        System.loadLibrary(NATIVE_LIB)
        nativeVerifyLicense(key, signerHex)
    } catch (t: Throwable) {
        Log.w(TAG, "native check unavailable: ${t.javaClass.simpleName}")
        false
    }

    private external fun nativeVerifyLicense(key: String, signerHex: String): Boolean

    /** SHA-256 сертификата, которым подписан установленный APK (hex). */
    private fun signerDigestHex(context: Context): String = try {
        val pm = context.packageManager
        val pkg = context.packageName
        val cert: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            val si = info.signingInfo
            val signers =
                if (si != null && si.hasMultipleSigners()) si.apkContentsSigners
                else si?.signingCertificateHistory
            signers?.firstOrNull()?.toByteArray()
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
                .signatures?.firstOrNull()?.toByteArray()
        }
        cert?.let { sha256Hex(it) }.orEmpty()
    } catch (e: Exception) {
        Log.w(TAG, "signer digest failed: ${e.javaClass.simpleName}")
        ""
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    /**
     * Поля лицензии — только после успешной нативной проверки: формат, продукт
     * и подпись к этому моменту уже проверены в libexguard, здесь лишь разбор.
     */
    private fun parseApproved(normalizedKey: String): License? = try {
        val dash = normalizedKey.indexOf('-')
        if (dash <= 0) {
            null
        } else {
            val body = normalizedKey.substring(dash + 1)
            val dot = body.indexOf('.')
            if (dot <= 0 || dot == body.length - 1) {
                null
            } else {
                val payload = Base64.getUrlDecoder().decode(body.substring(0, dot))
                val fields = String(payload, StandardCharsets.UTF_8).split("|")
                val issuedAt = fields.getOrNull(3)?.toLongOrNull()
                if (fields.size != 5 || issuedAt == null) {
                    null
                } else {
                    License(
                        orderId = fields[1].ifBlank { "-" },
                        email = fields[2],
                        issuedAtSec = issuedAt,
                        product = fields[4],
                    )
                }
            }
        }
    } catch (e: Exception) {
        null
    }
}

package com.subq.enginex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.RuntimeEnvironment
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * Офлайн-лицензия Pro: формат ключа, проверка подписи ECDSA P-256,
 * устойчивость к подмене payload и мусору, отсутствие Pro без ключа.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProTest {

    private val product = "enginex-pro"

    private fun keyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()

    private fun b64(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun sign(payload: String, privateKey: PrivateKey): String {
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val signature = Signature.getInstance("SHA256withECDSA").apply {
            initSign(privateKey)
            update(bytes)
        }.sign()
        return "EX1-" + b64(bytes) + "." + b64(signature)
    }

    /** Чистая проверка формата ключа публичным ключом (в приложении её нет — прод проверяет native). */
    private fun verifyWith(normalizedKey: String, publicKey: PublicKey): Pro.License? {
        if (!normalizedKey.startsWith("EX1-")) return null
        val body = normalizedKey.removePrefix("EX1-")
        val dot = body.indexOf('.')
        if (dot <= 0 || dot == body.length - 1) return null
        return try {
            val payload = Base64.getUrlDecoder().decode(body.substring(0, dot))
            val signature = Base64.getUrlDecoder().decode(body.substring(dot + 1))
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(publicKey)
            verifier.update(payload)
            if (!verifier.verify(signature)) return null
            val fields = String(payload, StandardCharsets.UTF_8).split("|")
            val issuedAt = fields.getOrNull(3)?.toLongOrNull()
            if (fields.size != 5 || fields[0] != "v1" || fields[4] != product || issuedAt == null) {
                return null
            }
            Pro.License(
                orderId = fields[1].ifBlank { "-" },
                email = fields[2],
                issuedAtSec = issuedAt,
                product = fields[4],
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun payload(
        order: String = "ORDER-1",
        email: String = "buyer@example.com",
        issued: String = "1795000000",
        prod: String = product,
    ): String = "v1|$order|$email|$issued|$prod"

    @Test
    fun validKey_parsesFields() {
        val kp = keyPair()
        val raw = sign(payload(), kp.private)
        val lic = verifyWith(raw, kp.public)
        assertNotNull(lic)
        assertEquals("ORDER-1", lic!!.orderId)
        assertEquals("buyer@example.com", lic.email)
        assertEquals(1795000000L, lic.issuedAtSec)
        assertEquals(product, lic.product)
    }

    @Test
    fun whitespaceInCopiedKey_isIgnored() {
        val kp = keyPair()
        val wrapped = sign(payload(), kp.private).chunked(40).joinToString("\n  ")
        val lic = verifyWith(Pro.normalize(wrapped), kp.public)
        assertNotNull(lic)
        assertEquals("ORDER-1", lic!!.orderId)
    }

    @Test
    fun tamperedPayload_isRejected() {
        val kp = keyPair()
        val raw = sign(payload(), kp.private)
        val dot = raw.indexOf('.')
        val original = String(Base64.getUrlDecoder().decode(raw.substring(4, dot)))
        val forgedPayload = original.replace("buyer@example.com", "attacker@example.com")
        val forged = "EX1-" + b64(forgedPayload.toByteArray()) + raw.substring(dot)
        assertNull(verifyWith(forged, kp.public))
    }

    @Test
    fun keySignedByDifferentPrivateKey_isRejected() {
        val seller = keyPair()
        val attacker = keyPair()
        val raw = sign(payload(), attacker.private)
        assertNull(verifyWith(raw, seller.public))
    }

    @Test
    fun wrongProductOrPayloadShape_isRejected() {
        val kp = keyPair()
        assertNull(verifyWith(sign(payload(prod = "other-app"), kp.private), kp.public))
        assertNull(verifyWith(sign("v1|ORDER-1|buyer@example.com|1795000000", kp.private), kp.public))
        assertNull(verifyWith(sign(payload(issued = "not-a-number"), kp.private), kp.public))
    }

    @Test
    fun malformedKeys_areRejected() {
        val kp = keyPair()
        val valid = sign(payload(), kp.private)
        assertNull(verifyWith("", kp.public))
        assertNull(verifyWith(valid.removePrefix("EX1-"), kp.public))
        assertNull(verifyWith("EX1-", kp.public))
        assertNull(verifyWith("EX1-abc", kp.public))
        assertNull(verifyWith("EX1-%%%.%%%", kp.public))
        assertNull(verifyWith("EX1-" + valid.substring(4).substringBefore('.') + ".", kp.public))
    }

    @Test
    fun noLicense_meansNotPro_andInvalidActivationIsNotSaved() {
        val ctx = RuntimeEnvironment.getApplication()
        assertFalse(Pro.isPro(ctx))
        assertNull(Pro.current(ctx))
        assertNull(Pro.activate(ctx, "EX1-garbage"))
        assertFalse(Pro.isPro(ctx))
        assertNull(Pro.activate(ctx, ""))
        assertFalse(Pro.isPro(ctx))
    }
}

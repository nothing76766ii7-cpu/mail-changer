package com.app.mailchanger.data.totp

import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * RFC 6238 TOTP — HMAC-SHA1, 30 s step, 6 digits, ±1 step drift.
 * Pure Kotlin on javax.crypto (ships in every Android runtime), no external library.
 */
object TotpEngine {

    private const val STEP_SECONDS = 30L
    private const val DIGITS = 6
    private const val MODULO = 1_000_000
    private val STATIC_CODE = Regex("^\\d{6}$")
    private val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    /**
     * Live code for [base32Secret] at [atMillis].
     * A literal 6-digit value is treated as a pre-generated static code and passed through
     * (Format B allows `email:password:123456`).
     */
    fun generateCode(base32Secret: String, atMillis: Long = System.currentTimeMillis()): String {
        val secret = base32Secret.trim().replace(" ", "")
        require(secret.isNotEmpty()) { "empty TOTP secret" }
        if (STATIC_CODE.matches(secret)) return secret

        val key = base32Decode(secret)
        val counter = atMillis / 1000L / STEP_SECONDS
        return hotp(key, counter)
    }

    /** True if [code] matches at T-1, T or T+1 (±1 step drift, PRD §5.2). */
    fun isValid(base32Secret: String, code: String, driftSteps: Int = 1): Boolean =
        isValid(base32Secret, code, System.currentTimeMillis(), driftSteps)

    /** Deterministic variant anchored at [atMillis] — used by tests. */
    fun isValid(base32Secret: String, code: String, atMillis: Long, driftSteps: Int = 1): Boolean {
        val candidate = code.trim()
        if (!Regex("^\\d{6}$").matches(candidate)) return false
        for (drift in -driftSteps..driftSteps) {
            val at = atMillis + drift * STEP_SECONDS * 1000L
            if (generateCode(base32Secret, at) == candidate) return true
        }
        return false
    }

    private fun hotp(key: ByteArray, counter: Long): String {
        val data = ByteBuffer.allocate(8).putLong(counter).array()
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key, "HmacSHA1"))
        val hash = mac.doFinal(data)

        val offset = hash[hash.size - 1].toInt() and 0x0f
        val binary =
            ((hash[offset].toInt() and 0x7f) shl 24) or
                ((hash[offset + 1].toInt() and 0xff) shl 16) or
                ((hash[offset + 2].toInt() and 0xff) shl 8) or
                (hash[offset + 3].toInt() and 0xff)

        return (binary % MODULO).toString().padStart(DIGITS, '0')
    }

    /** RFC 4648 base32, padding optional, case-insensitive. */
    fun base32Decode(input: String): ByteArray {
        val clean = input.trim().trimEnd('=').uppercase()
        require(clean.isNotEmpty()) { "empty base32 secret" }

        var buffer = 0
        var bitsLeft = 0
        val out = ArrayList<Byte>(clean.length * 5 / 8)

        for (ch in clean) {
            val value = BASE32_ALPHABET.indexOf(ch)
            require(value >= 0) { "invalid base32 character: $ch" }
            buffer = (buffer shl 5) or value
            bitsLeft += 5
            if (bitsLeft >= 8) {
                bitsLeft -= 8
                out.add(((buffer shr bitsLeft) and 0xff).toByte())
            }
        }
        return out.toByteArray()
    }
}

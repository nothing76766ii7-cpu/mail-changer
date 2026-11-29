package com.app.mailchanger

import com.app.mailchanger.data.totp.TotpEngine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TotpEngineTest {

    // RFC 6238 Appendix B seed: ASCII "12345678901234567890"
    private val seed = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"

    @Test
    fun rfc6238VectorsTruncatedToSixDigits() {
        // RFC 6238 test vectors are 8-digit; last 6 digits are the 6-digit truncation
        assertEquals("287082", TotpEngine.generateCode(seed, 59_000L))
        assertEquals("081804", TotpEngine.generateCode(seed, 1_111_111_109_000L))
        assertEquals("050471", TotpEngine.generateCode(seed, 1_111_111_111_000L))
    }

    @Test
    fun base32DecodeMatchesAsciiSeed() {
        val decoded = TotpEngine.base32Decode(seed)
        assertArrayEquals("12345678901234567890".toByteArray(), decoded)
    }

    @Test
    fun acceptsLowercaseAndMissingPadding() {
        assertEquals(
            TotpEngine.generateCode(seed, 59_000L),
            TotpEngine.generateCode(seed.lowercase().trimEnd('='), 59_000L)
        )
    }

    @Test
    fun staticSixDigitCodePassesThrough() {
        assertEquals("123456", TotpEngine.generateCode("123456", 0L))
    }

    @Test
    fun isValidAcceptsDriftWindow() {
        val now = 1_111_111_109_000L
        val previousStep = TotpEngine.generateCode(seed, now - 30_000L)
        // code generated one step in the past must validate against "now"
        val valid = TotpEngine.isValid(seed, previousStep, now)
        assertTrue(valid)
    }
}

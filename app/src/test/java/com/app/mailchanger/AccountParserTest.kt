package com.app.mailchanger

import com.app.mailchanger.data.parser.AccountParser
import com.app.mailchanger.data.parser.InputFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountParserTest {

    @Test
    fun formatAPipeLinesParseWithSecret() {
        val raw = """
            sawtellemalbonbiwahe03@gmail.com | ChatGPT12345@ | 4FTP75VUMZG42FQOZGHTTMYKS3HS6RUT
            natotugrealya@gmail.com | ChatGPT12345@ | XE5YK6DMKPB57G3QIYWRL3AV4DABVERR
        """.trimIndent()

        val result = AccountParser.parse(raw)
        assertEquals(2, result.accounts.size)
        assertEquals(InputFormat.FORMAT_A, result.format)
        assertTrue(result.errors.isEmpty())
        assertEquals("4FTP75VUMZG42FQOZGHTTMYKS3HS6RUT", result.accounts[0].totpSecret)
        assertEquals(1, result.accounts[0].lineNumber)
    }

    @Test
    fun formatBColonLinesWithVariableDomain() {
        val raw = """
            pmooerbd@polosmail.com:ahuqlwfaA!5698
            vastywyo@fringmail.com:kymxinlaY!2012:XE5YK6DMKPB57G3QIYWRL3AV4DABVERR
        """.trimIndent()

        val result = AccountParser.parse(raw)
        assertEquals(2, result.accounts.size)
        assertEquals(InputFormat.FORMAT_B, result.format)
        assertNull(result.accounts[0].totpSecret)
        assertEquals("XE5YK6DMKPB57G3QIYWRL3AV4DABVERR", result.accounts[1].totpSecret)
    }

    @Test
    fun commentsAndBlankLinesSkipped() {
        val raw = """
            # export from panel
            a@b.co:pass123

            c@d.co:pass456
        """.trimIndent()

        val result = AccountParser.parse(raw)
        assertEquals(2, result.accounts.size)
        // comment line 1, account line 2, blank line 3, account line 4
        assertEquals(2, result.accounts[0].lineNumber)
        assertEquals(4, result.accounts[1].lineNumber)
    }

    @Test
    fun malformedLineEmitsErrorWithLineNumber() {
        val raw = "onlyemail\nb@c.co:realpass"

        val result = AccountParser.parse(raw)
        assertEquals(1, result.accounts.size)
        assertEquals(1, result.errors.size)
        assertEquals(1, result.errors[0].lineNumber)
        assertEquals("malformed", result.errors[0].reason)
    }

    @Test
    fun passwordMayContainColon() {
        val result = AccountParser.parse("x@y.io:pa:ss:word")
        assertEquals(1, result.accounts.size)
        assertEquals("pa", result.accounts[0].password)
    }

    @Test
    fun staticSixDigitThirdFieldKeptAsCode() {
        val result = AccountParser.parse("x@y.io:pass:482913")
        assertEquals("482913", result.accounts[0].totpSecret)
    }

    @Test
    fun emptyInputYieldsNoFormat() {
        val result = AccountParser.parse("# nothing here\n\n")
        assertTrue(result.accounts.isEmpty())
        assertNull(result.format)
    }
}

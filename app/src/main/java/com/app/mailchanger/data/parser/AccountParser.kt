package com.app.mailchanger.data.parser

import com.app.mailchanger.data.model.Account

/** Detected input flavor, surfaced as the chip on InputScreen. */
enum class InputFormat { FORMAT_A, FORMAT_B }

data class ParseError(
    val lineNumber: Int,
    val reason: String
)

data class ParseResult(
    val accounts: List<Account>,
    val errors: List<ParseError>,
    val format: InputFormat?
)

/**
 * PRD §3 parser:
 *  - pipe first; if that yields < 2 non-empty fields, try colon
 *  - trim every field, skip `#` comments and blank lines
 *  - < 2 non-empty fields -> ParseError with line number
 *  - field 3 kept when it looks like base32 or a 6-digit code
 */
object AccountParser {

    // base32 secret: RFC 4648 alphabet, 16+ chars (PRD samples are 32)
    private val BASE32_SECRET = Regex("^[A-Za-z2-7=]{16,}$")
    private val STATIC_CODE = Regex("^\\d{6}$")

    fun parse(raw: String): ParseResult {
        val accounts = mutableListOf<Account>()
        val errors = mutableListOf<ParseError>()
        var formatA = 0
        var formatB = 0

        raw.lineSequence().forEachIndexed { index, line ->
            val lineNumber = index + 1
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEachIndexed

            val pipeFields = trimmed.split("|").map { it.trim() }
            val fields: List<String>
            val format: InputFormat

            if (pipeFields.count { it.isNotEmpty() } >= 2) {
                fields = pipeFields
                format = InputFormat.FORMAT_A
                formatA++
            } else {
                // limit=3: password may itself contain colons, third slot holds optional 2FA
                val colonFields = trimmed.split(":", limit = 3).map { it.trim() }
                if (colonFields.count { it.isNotEmpty() } < 2) {
                    errors += ParseError(lineNumber, "malformed")
                    return@forEachIndexed
                }
                fields = colonFields
                format = InputFormat.FORMAT_B
                formatB++
            }

            val email = fields[0]
            val password = fields[1]
            if (email.isEmpty() || password.isEmpty()) {
                errors += ParseError(lineNumber, "malformed")
                return@forEachIndexed
            }

            val third = fields.getOrNull(2).orEmpty()
            val totp = when {
                third.isEmpty() -> null
                BASE32_SECRET.matches(third) -> third.uppercase()
                STATIC_CODE.matches(third) -> third
                else -> null
            }

            accounts += Account(
                email = email,
                password = password,
                totpSecret = totp,
                lineNumber = lineNumber
            )
        }

        val format = when {
            formatA > formatB -> InputFormat.FORMAT_A
            formatB > formatA -> InputFormat.FORMAT_B
            formatA > 0 -> InputFormat.FORMAT_A
            else -> null
        }
        return ParseResult(accounts, errors, format)
    }
}

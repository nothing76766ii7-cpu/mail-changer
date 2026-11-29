package com.app.mailchanger.data.model

/**
 * One parsed account line.
 *
 * @param totpSecret base32 TOTP secret (Format A, optional Format B).
 *   A literal 6-digit code is also accepted and passed through by TotpEngine.
 * @param lineNumber 1-based source line, used in ParseError and result rows.
 */
data class Account(
    val email: String,
    val password: String,
    val totpSecret: String? = null,
    val lineNumber: Int
)

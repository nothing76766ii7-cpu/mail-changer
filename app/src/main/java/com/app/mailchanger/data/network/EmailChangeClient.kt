package com.app.mailchanger.data.network

import com.app.mailchanger.data.model.AppConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Properties
import javax.mail.Folder
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.Session
import javax.mail.internet.InternetAddress
import javax.mail.search.FromTerm

/**
 * PRD §5.5 — POST https://api.openai.com/dashboard/user/email {"email": <new>}.
 * 200 = MAIL_CHANGE_PENDING (confirmation mail sent); optional auto-confirm reads the
 * no-reply@openai.com mail over IMAP, extracts the confirmation URL, GETs it with the
 * account's cookie jar.
 */
class EmailChangeClient(private val config: AppConfig) {

    sealed class Outcome {
        object Pending : Outcome()
        data class Rejected(val httpCode: Int, val body: String) : Outcome()
    }

    sealed class ConfirmOutcome {
        object Confirmed : ConfirmOutcome()
        data class Failed(val reason: String) : ConfirmOutcome()
    }

    suspend fun requestChange(session: AuthSession, newEmail: String): Outcome =
        withContext(Dispatchers.IO) {
            val body = JSONObject_email(newEmail)
            session.client.newCall(
                Request.Builder()
                    .url(EMAIL_URL)
                    .header("Authorization", "Bearer ${session.accessToken}")
                    .post(body.toRequestBody(JSON_MEDIA))
                    .build()
            ).execute().use { response ->
                response.throwIfTransient()
                if (response.isSuccessful) Outcome.Pending
                else Outcome.Rejected(response.code, response.body?.string().orEmpty().take(300))
            }
        }

    /** Open IMAP, newest no-reply@openai.com message, first confirm-ish URL, GET it. */
    suspend fun confirmViaFirstmail(session: AuthSession): ConfirmOutcome =
        withContext(Dispatchers.IO) {
            try {
                val url = fetchConfirmationUrl()
                    ?: return@withContext ConfirmOutcome.Failed("no confirmation URL in inbox")

                val response = session.client.newCall(Request.Builder().url(url).build()).execute()
                response.use {
                    it.throwIfTransient()
                    if (it.isSuccessful) ConfirmOutcome.Confirmed
                    else ConfirmOutcome.Failed("confirm GET HTTP ${it.code}")
                }
            } catch (e: Exception) {
                // transient 429/5xx propagates through throwIfTransient to the worker retry
                if (e is TransientHttpException) throw e
                ConfirmOutcome.Failed(e.message ?: e.javaClass.simpleName)
            }
        }

    private fun fetchConfirmationUrl(): String? {
        val properties = Properties().apply {
            put("mail.store.protocol", "imaps")
            put("mail.imaps.ssl.enable", "true")
            put("mail.imaps.connectiontimeout", "15000")
            put("mail.imaps.timeout", "30000")
        }
        val store = Session.getInstance(properties).getStore("imaps")
        try {
            store.connect(config.imapHost, config.imapPort, config.imapUser, config.imapPass)
            val folder = store.getFolder("INBOX")
            folder.open(Folder.READ_ONLY)
            try {
                val found = folder.search(FromTerm(InternetAddress(FROM_ADDRESS)))
                val newest = found
                    .sortedByDescending { it.receivedDate?.time ?: 0L }
                    .take(10)
                for (message in newest) {
                    val text = extractText(message) ?: continue
                    val urls = URL_REGEX.findAll(text).map { it.value }.toList()
                    if (urls.isEmpty()) continue
                    urls.firstOrNull { CONFIRM_HINT.containsMatchIn(it) }?.let { return it }
                    urls.firstOrNull { "openai.com" in it }?.let { return it }
                    return urls.first()
                }
                return null
            } finally {
                folder.close(false)
            }
        } finally {
            store.close()
        }
    }

    private fun extractText(part: Part): String? {
        val content = part.content ?: return null
        return when (content) {
            is String -> content
            is Multipart -> {
                for (i in 0 until content.count) {
                    val child = content.getBodyPart(i)
                    val text = extractText(child) ?: continue
                    if (text.isNotBlank()) return text
                }
                null
            }
            else -> null
        }
    }

    private fun JSONObject_email(newEmail: String): String =
        org.json.JSONObject().put("email", newEmail).toString()

    private companion object {
        const val EMAIL_URL = "https://api.openai.com/dashboard/user/email"
        const val FROM_ADDRESS = "no-reply@openai.com"
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        val URL_REGEX = Regex("""https?://[^\s"'<>)\]]+""")
        val CONFIRM_HINT = Regex("confirm|verify|email", RegexOption.IGNORE_CASE)
    }
}

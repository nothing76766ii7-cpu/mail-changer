package com.app.mailchanger.data.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * PRD §5.4 — POST https://api.openai.com/dashboard/user/mfa {"action":"disable"}.
 * 200 {"success":true} = disabled; "not enabled" response = NOT_ENABLED (continue to
 * email change); any other non-200 retries once with the password fallback body.
 */
class MfaClient {

    sealed class Outcome {
        object Disabled : Outcome()
        object NotEnabled : Outcome()
        data class Rejected(val httpCode: Int, val body: String) : Outcome()
    }

    suspend fun disable(session: AuthSession): Outcome = withContext(Dispatchers.IO) {
        val plain = post(session, JSONObject().put("action", "disable").toString())
        if (isNotEnabled(plain.second)) return@withContext Outcome.NotEnabled
        if (isSuccess(plain.first, plain.second)) return@withContext Outcome.Disabled

        val withPassword = post(
            session,
            JSONObject()
                .put("action", "disable")
                .put("password", session.password)
                .toString()
        )
        when {
            isNotEnabled(withPassword.second) -> Outcome.NotEnabled
            isSuccess(withPassword.first, withPassword.second) -> Outcome.Disabled
            else -> Outcome.Rejected(withPassword.first, withPassword.second.take(300))
        }
    }

    private fun post(session: AuthSession, jsonBody: String): Pair<Int, String> =
        session.client.newCall(
            Request.Builder()
                .url(MFA_URL)
                .header("Authorization", "Bearer ${session.accessToken}")
                .post(jsonBody.toRequestBody(JSON_MEDIA))
                .build()
        ).execute().use { response ->
            response.throwIfTransient()
            response.code to response.body?.string().orEmpty()
        }

    private fun isSuccess(code: Int, body: String): Boolean {
        if (code != 200) return false
        val success = runCatching { JSONObject(body).optBoolean("success", false) }.getOrDefault(false)
        return success || "\"error\"" !in body
    }

    private fun isNotEnabled(body: String): Boolean {
        val lower = body.lowercase()
        return "not enabled" in lower || "not_enabled" in lower || "not active" in lower ||
            "no mfa" in lower || "mfa is not" in lower || "not_mfa" in lower
    }

    private companion object {
        const val MFA_URL = "https://api.openai.com/dashboard/user/mfa"
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}

package com.app.mailchanger.data.worker

import com.app.mailchanger.data.model.Account
import com.app.mailchanger.data.model.AccountResult
import com.app.mailchanger.data.model.AppConfig
import com.app.mailchanger.data.model.ResultStatus
import com.app.mailchanger.data.network.AuthResult
import com.app.mailchanger.data.network.EmailChangeClient
import com.app.mailchanger.data.network.MfaClient
import com.app.mailchanger.data.network.OpenAiAuthClient
import com.app.mailchanger.data.network.TransientHttpException
import kotlinx.coroutines.delay
import kotlin.random.Random

/**
 * PRD §5.6 — one account end to end:
 *   auth -> remove 2FA -> change email -> optional confirm.
 * Random delay (delayMin..delayMax s) fires between every HTTP step, not just between
 * accounts. 429/5xx retry: base 10s, x2, cap 60s, retryMax attempts.
 */
class AccountWorker(
    private val config: AppConfig,
    private val authClient: OpenAiAuthClient,
    private val mfaClient: MfaClient,
    private val emailClient: EmailChangeClient
) {

    suspend fun run(account: Account): AccountResult {
        var phase = PHASE_AUTH
        try {
            // Step 1 — authenticate
            val auth = withRetry { authClient.login(account.email, account.password, account.totpSecret) }
            when (auth) {
                is AuthResult.Failure -> return result(account, auth.status, null, auth.reason)
                is AuthResult.Success -> Unit
            }
            val session = (auth as AuthResult.Success).session
            phase = PHASE_MFA
            stepDelay()

            // Step 2 — remove 2FA
            var mfaSkipped = false
            when (val mfa = withRetry { mfaClient.disable(session) }) {
                MfaClient.Outcome.NotEnabled -> mfaSkipped = true
                MfaClient.Outcome.Disabled -> Unit
                is MfaClient.Outcome.Rejected ->
                    return result(
                        account, ResultStatus.TWO_FA_REMOVE_FAIL, null,
                        "mfa disable HTTP ${mfa.httpCode}: ${mfa.body}"
                    )
            }
            phase = PHASE_EMAIL
            stepDelay()

            // Step 3 — change email
            val newEmail = config.resolveTargetEmail(account.email)
            when (val change = withRetry { emailClient.requestChange(session, newEmail) }) {
                is EmailChangeClient.Outcome.Rejected ->
                    return result(
                        account, ResultStatus.MAIL_CHANGE_FAIL, newEmail,
                        "email change HTTP ${change.httpCode}: ${change.body}"
                    )
                EmailChangeClient.Outcome.Pending -> Unit
            }
            phase = PHASE_CONFIRM

            // Step 4 — confirmation
            val mfaNote = if (mfaSkipped) "2FA not enabled (skipped); " else "2FA removed; "
            if (!config.autoConfirm) {
                val status = if (mfaSkipped) ResultStatus.TWO_FA_SKIP else ResultStatus.MAIL_CHANGE_PENDING
                return result(account, status, newEmail, mfaNote + "confirmation mail sent")
            }

            return when (val confirm = withRetry { emailClient.confirmViaFirstmail(session) }) {
                is EmailChangeClient.ConfirmOutcome.Failed ->
                    result(account, ResultStatus.CONFIRM_FAIL, newEmail, mfaNote + confirm.reason)
                EmailChangeClient.ConfirmOutcome.Confirmed ->
                    result(
                        account,
                        if (mfaSkipped) ResultStatus.TWO_FA_SKIP else ResultStatus.OK,
                        newEmail,
                        mfaNote + "confirmed"
                    )
            }
        } catch (e: RateLimitExhausted) {
            return result(
                account, ResultStatus.RATE_LIMITED, null,
                "429 after ${config.retryMax} attempts at $phase"
            )
        } catch (e: TransientHttpException) {
            val status = when (phase) {
                PHASE_AUTH -> ResultStatus.AUTH_FAIL
                PHASE_MFA -> ResultStatus.TWO_FA_REMOVE_FAIL
                PHASE_EMAIL -> ResultStatus.MAIL_CHANGE_FAIL
                else -> ResultStatus.CONFIRM_FAIL
            }
            return result(account, status, null, "HTTP ${e.httpCode} at $phase: ${e.message}")
        }
    }

    private fun result(account: Account, status: ResultStatus, newEmail: String?, detail: String?) =
        AccountResult(account = account, status = status, newEmail = newEmail, detail = detail)

    private suspend fun stepDelay() {
        val min = config.delayMin.coerceAtMost(config.delayMax)
        val max = config.delayMax.coerceAtLeast(config.delayMin)
        val seconds = if (min == max) min else Random.nextInt(min, max + 1)
        delay(seconds * 1000L)
    }

    /** PRD §5.6 backoff: 10s base, x2 multiplier, 60s cap, retryMax attempts. */
    private suspend fun <T> withRetry(block: suspend () -> T): T {
        var attempt = 0
        var backoffMs = BACKOFF_BASE_MS
        while (true) {
            try {
                return block()
            } catch (e: TransientHttpException) {
                attempt++
                if (attempt >= config.retryMax) {
                    if (e.httpCode == 429) throw RateLimitExhausted(e) else throw e
                }
                delay(backoffMs)
                backoffMs = (backoffMs * BACKOFF_MULTIPLIER).coerceAtMost(BACKOFF_MAX_MS)
            }
        }
    }

    companion object {
        private const val PHASE_AUTH = "auth"
        private const val PHASE_MFA = "mfa"
        private const val PHASE_EMAIL = "email"
        private const val PHASE_CONFIRM = "confirm"
        private const val BACKOFF_BASE_MS = 10_000L
        private const val BACKOFF_MULTIPLIER = 2L
        private const val BACKOFF_MAX_MS = 60_000L
    }
}

/** Retries already spent on a 429 — surfaces as RATE_LIMITED (PRD enum). */
class RateLimitExhausted(cause: TransientHttpException) : Exception(cause)

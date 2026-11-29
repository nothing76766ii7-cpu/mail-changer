package com.app.mailchanger.data.model

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

enum class TargetMode { SINGLE, PER_ACCOUNT }

data class AppConfig(
    val mode: TargetMode = TargetMode.PER_ACCOUNT,
    val targetEmail: String = "",
    val firstmailDomain: String = "firstmail.ltd",
    val workers: Int = 2,
    val delayMin: Int = 1,
    val delayMax: Int = 5,
    val retryMax: Int = 3,
    val proxies: List<String> = emptyList(),
    val autoConfirm: Boolean = false,
    // FILL: confirm with the Firstmail provider — PRD Q3 default guess, port 993 SSL.
    val imapHost: String = "imap.firstmail.ltd",
    val imapPort: Int = 993,
    val imapUser: String = "",
    val imapPass: String = ""
) {
    /** MODE 1 returns the fixed target; MODE 2 derives username@firstmailDomain. */
    fun resolveTargetEmail(original: String): String = when (mode) {
        TargetMode.SINGLE -> targetEmail.trim()
        TargetMode.PER_ACCOUNT -> original.substringBefore('@') + "@" + firstmailDomain.trim()
    }
}

private val Context.configDataStore by preferencesDataStore(name = "mail_changer_config")

private object Keys {
    val MODE = stringPreferencesKey("mode")
    val TARGET_EMAIL = stringPreferencesKey("targetEmail")
    val FIRSTMAIL_DOMAIN = stringPreferencesKey("firstmailDomain")
    val WORKERS = intPreferencesKey("workers")
    val DELAY_MIN = intPreferencesKey("delayMin")
    val DELAY_MAX = intPreferencesKey("delayMax")
    val RETRY_MAX = intPreferencesKey("retryMax")
    val PROXIES = stringPreferencesKey("proxies")
    val AUTO_CONFIRM = booleanPreferencesKey("autoConfirm")
    val IMAP_HOST = stringPreferencesKey("imapHost")
    val IMAP_PORT = intPreferencesKey("imapPort")
    val IMAP_USER = stringPreferencesKey("imapUser")
    val IMAP_PASS = stringPreferencesKey("imapPass")
}

/** Jetpack DataStore persistence for AppConfig (PRD §7). */
object AppConfigStore {
    private val json = Json { encodeDefaults = true }
    private val proxyListSerializer = ListSerializer(String.serializer())

    fun config(context: Context): Flow<AppConfig> = context.configDataStore.data.map { p ->
        AppConfig(
            mode = runCatching { TargetMode.valueOf(p[Keys.MODE] ?: "") }.getOrDefault(TargetMode.PER_ACCOUNT),
            targetEmail = p[Keys.TARGET_EMAIL] ?: "",
            firstmailDomain = p[Keys.FIRSTMAIL_DOMAIN] ?: "firstmail.ltd",
            workers = p[Keys.WORKERS] ?: 2,
            delayMin = p[Keys.DELAY_MIN] ?: 1,
            delayMax = p[Keys.DELAY_MAX] ?: 5,
            retryMax = p[Keys.RETRY_MAX] ?: 3,
            proxies = p[Keys.PROXIES]?.let { runCatching { json.decodeFromString(proxyListSerializer, it) }.getOrDefault(emptyList()) } ?: emptyList(),
            autoConfirm = p[Keys.AUTO_CONFIRM] ?: false,
            imapHost = p[Keys.IMAP_HOST] ?: "imap.firstmail.ltd",
            imapPort = p[Keys.IMAP_PORT] ?: 993,
            imapUser = p[Keys.IMAP_USER] ?: "",
            imapPass = p[Keys.IMAP_PASS] ?: ""
        )
    }

    suspend fun read(context: Context): AppConfig = config(context).first()

    suspend fun write(context: Context, cfg: AppConfig) {
        context.configDataStore.edit { p ->
            p[Keys.MODE] = cfg.mode.name
            p[Keys.TARGET_EMAIL] = cfg.targetEmail
            p[Keys.FIRSTMAIL_DOMAIN] = cfg.firstmailDomain
            p[Keys.WORKERS] = cfg.workers.coerceIn(1, 5)
            p[Keys.DELAY_MIN] = cfg.delayMin.coerceIn(1, 15)
            p[Keys.DELAY_MAX] = cfg.delayMax.coerceIn(1, 15)
            p[Keys.RETRY_MAX] = cfg.retryMax.coerceIn(1, 5)
            p[Keys.PROXIES] = json.encodeToString(proxyListSerializer, cfg.proxies)
            p[Keys.AUTO_CONFIRM] = cfg.autoConfirm
            p[Keys.IMAP_HOST] = cfg.imapHost
            p[Keys.IMAP_PORT] = cfg.imapPort
            p[Keys.IMAP_USER] = cfg.imapUser
            p[Keys.IMAP_PASS] = cfg.imapPass
        }
    }
}

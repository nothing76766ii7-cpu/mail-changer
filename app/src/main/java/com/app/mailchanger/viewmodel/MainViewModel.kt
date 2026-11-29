package com.app.mailchanger.viewmodel

import android.app.Application
import android.content.ContentValues
import android.os.Build
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.app.mailchanger.data.model.Account
import com.app.mailchanger.data.model.AccountResult
import com.app.mailchanger.data.model.AppConfig
import com.app.mailchanger.data.model.AppConfigStore
import com.app.mailchanger.data.model.ResultStatus
import com.app.mailchanger.data.worker.WorkerPool
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val _results = MutableStateFlow<List<AccountResult>>(emptyList())
    val results: StateFlow<List<AccountResult>> = _results

    private val _progress = MutableStateFlow(0 to 0)
    val progress: StateFlow<Pair<Int, Int>> = _progress

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _config = MutableStateFlow(AppConfig())
    val config: StateFlow<AppConfig> = _config

    private val pool = WorkerPool(application)
    private var startedAt = 0L

    init {
        viewModelScope.launch {
            AppConfigStore.config(getApplication<Application>()).collect { _config.value = it }
        }
    }

    fun start(accounts: List<Account>) {
        if (accounts.isEmpty() || _running.value) return
        _results.value = emptyList()
        _progress.value = 0 to accounts.size
        _running.value = true
        startedAt = System.currentTimeMillis()
        pool.start(
            accounts = accounts,
            config = _config.value,
            onResult = { r -> _results.value = _results.value + r },
            onProgress = { completed, total -> _progress.value = completed to total },
            onDone = { _running.value = false }
        )
    }

    fun stop() {
        pool.stop()
        _running.value = false
    }

    fun saveConfig(cfg: AppConfig) {
        viewModelScope.launch { AppConfigStore.write(getApplication<Application>(), cfg) }
    }

    /** PRD §5.8 text log — returns the stored path, null when there is nothing to write. */
    fun export(): String? {
        val text = buildLog() ?: return null
        val name = "mail_changer_results_${System.currentTimeMillis()}.txt"
        val context = getApplication<Application>()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(
                    android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                ) ?: return null
                context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                    ?: return null
                values.clear()
                values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
                "Downloads/$name"
            } else {
                // API 24-28: no MediaStore Downloads — app-specific dir needs no permission
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
                val file = File(dir, name)
                file.writeText(text)
                file.absolutePath
            }
        } catch (e: Exception) {
            null
        }
    }

    fun buildLog(): String? {
        val snapshot = _results.value
        if (snapshot.isEmpty()) return null
        val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

        val lines = snapshot.map { r ->
            val newEmail = r.newEmail ?: "-"
            val detail = r.detail ?: "-"
            "[${r.status}] ${r.account.email} -> $newEmail | $detail | ${timeFormat.format(Date(r.timestamp))}"
        }

        val ok = snapshot.count { it.status == ResultStatus.OK || it.status == ResultStatus.TWO_FA_SKIP }
        val pending = snapshot.count { it.status == ResultStatus.MAIL_CHANGE_PENDING }
        val failed = snapshot.size - ok - pending
        val elapsedSec = if (startedAt > 0) (System.currentTimeMillis() - startedAt) / 1000 else 0L

        return (lines + "DONE: $ok ok / $failed failed / $pending pending | elapsed: ${elapsedSec}s")
            .joinToString("\n")
    }
}

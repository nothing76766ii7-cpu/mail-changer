package com.app.mailchanger.data.worker

import android.content.Context
import com.app.mailchanger.data.model.Account
import com.app.mailchanger.data.model.AccountResult
import com.app.mailchanger.data.model.AppConfig
import com.app.mailchanger.data.model.ResultStatus
import com.app.mailchanger.data.network.EmailChangeClient
import com.app.mailchanger.data.network.HttpClientFactory
import com.app.mailchanger.data.network.MfaClient
import com.app.mailchanger.data.network.OpenAiAuthClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File

/**
 * PRD §5.6 — concurrency = AppConfig.workers (1..5), proxy round-robin per account,
 * results streamed one at a time through [onResult], stop = cancel the scope.
 */
class WorkerPool(private val appContext: Context) {

    private var scope: CoroutineScope? = null
    private var jobs: List<Job> = emptyList()

    val isRunning: Boolean get() = scope != null

    fun start(
        accounts: List<Account>,
        config: AppConfig,
        onResult: (AccountResult) -> Unit,
        onProgress: (completed: Int, total: Int) -> Unit,
        onDone: () -> Unit
    ) {
        stop()
        if (accounts.isEmpty()) {
            onDone()
            return
        }

        val sessionDir = File(appContext.filesDir, "sessions")
        val validProxies = config.proxies.filter { HttpClientFactory.isValidProxy(it) }
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = newScope

        val semaphore = Semaphore(config.workers.coerceIn(1, 5))
        val total = accounts.size
        val counter = java.util.concurrent.atomic.AtomicInteger(0)

        jobs = accounts.mapIndexed { index, account ->
            newScope.launch {
                semaphore.withPermit {
                    val proxySpec = if (validProxies.isNotEmpty()) validProxies[index % validProxies.size] else null
                    val client = HttpClientFactory.build(proxySpec, sessionDir, account.email)
                    val worker = AccountWorker(
                        config = config,
                        authClient = OpenAiAuthClient(client),
                        mfaClient = MfaClient(),
                        emailClient = EmailChangeClient(config)
                    )
                    val accountResult = try {
                        worker.run(account)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AccountResult(
                            account = account,
                            status = ResultStatus.AUTH_FAIL,
                            detail = e.message ?: e.javaClass.simpleName
                        )
                    }
                    onResult(accountResult)
                    val done = counter.incrementAndGet()
                    onProgress(done, total)
                }
            }
        }

        newScope.launch {
            jobs.joinAll()
            if (scope === newScope) {
                scope = null
                onDone()
            }
        }
    }

    fun stop() {
        scope?.cancel()
        scope = null
    }

    private suspend fun List<Job>.joinAll() = forEach { it.join() }
}

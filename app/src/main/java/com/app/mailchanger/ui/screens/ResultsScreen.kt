package com.app.mailchanger.ui.screens

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.app.mailchanger.data.model.AccountResult
import com.app.mailchanger.data.model.ResultStatus
import com.app.mailchanger.ui.theme.FailRed
import com.app.mailchanger.ui.theme.OkGreen
import com.app.mailchanger.ui.theme.PendingYellow
import com.app.mailchanger.ui.theme.SkipGrey
import com.app.mailchanger.viewmodel.MainViewModel
import kotlinx.coroutines.launch

private fun statusColor(status: ResultStatus): Color = when (status) {
    ResultStatus.OK -> OkGreen
    ResultStatus.TWO_FA_SKIP -> SkipGrey
    ResultStatus.MAIL_CHANGE_PENDING -> PendingYellow
    else -> FailRed
}

private fun statusLabel(status: ResultStatus): String = when (status) {
    ResultStatus.OK -> "OK"
    ResultStatus.TWO_FA_SKIP -> "SKIP"
    ResultStatus.MAIL_CHANGE_PENDING -> "PENDING"
    ResultStatus.RATE_LIMITED -> "RATE"
    ResultStatus.AUTH_FAIL -> "AUTH"
    ResultStatus.TWO_FA_FAIL -> "2FA"
    ResultStatus.TWO_FA_REMOVE_FAIL -> "2FA-X"
    ResultStatus.MAIL_CHANGE_FAIL -> "MAIL"
    ResultStatus.CONFIRM_FAIL -> "CONF"
    ResultStatus.PARSE_ERROR -> "PARSE"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResultsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val results by viewModel.results.collectAsState()
    val progress by viewModel.progress.collectAsState()
    val running by viewModel.running.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val okCount = results.count { it.status == ResultStatus.OK || it.status == ResultStatus.TWO_FA_SKIP }
    val pendingCount = results.count { it.status == ResultStatus.MAIL_CHANGE_PENDING }
    val failCount = results.size - okCount - pendingCount
    val fraction = if (progress.second > 0) progress.first.toFloat() / progress.second else 0f

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Results") },
                actions = {
                    if (running) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(end = 16.dp)
                                .size(20.dp),
                            strokeWidth = 2.dp
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { viewModel.stop() },
                    enabled = running,
                    modifier = Modifier.weight(1f)
                ) { Text("Stop") }
                OutlinedButton(
                    onClick = {
                        val path = viewModel.export()
                        scope.launch {
                            snackbarHostState.showSnackbar(path ?: "nothing to export yet")
                        }
                    },
                    enabled = results.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                ) { Text("Export") }
                Button(
                    onClick = {
                        val text = viewModel.buildLog() ?: return@Button
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                        }
                        context.startActivity(Intent.createChooser(send, "Share results"))
                    },
                    enabled = results.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                ) { Text("Share") }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "${progress.first} / ${progress.second}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip(onClick = {}, label = { Text("OK $okCount") })
                    AssistChip(onClick = {}, label = { Text("FAIL $failCount") })
                    AssistChip(onClick = {}, label = { Text("PENDING $pendingCount") })
                }
            }

            if (results.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (running) "starting…" else "no results — run accounts from Input",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        horizontal = 16.dp, vertical = 8.dp
                    )
                ) {
                    items(results, key = { it.account.lineNumber }) { result ->
                        ResultRow(result)
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultRow(result: AccountResult) {
    val color = statusColor(result.status)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = color.copy(alpha = 0.08f),
                shape = RoundedCornerShape(10.dp)
            )
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(color, CircleShape)
            )
            Text(
                statusLabel(result.status),
                color = color,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(start = 6.dp)
            )
            Text(
                result.account.email,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 8.dp)
            )
        }
        result.newEmail?.let { newEmail ->
            Text(
                "→ $newEmail",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace
            )
        }
        result.detail?.let { detail ->
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

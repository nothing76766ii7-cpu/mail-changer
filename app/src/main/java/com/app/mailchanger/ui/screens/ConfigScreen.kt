package com.app.mailchanger.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AnimatedVisibility
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.app.mailchanger.data.model.AppConfig
import com.app.mailchanger.data.model.TargetMode
import com.app.mailchanger.viewmodel.MainViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfigScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    val stored by viewModel.config.collectAsState()
    var draft by remember { mutableStateOf<AppConfig?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(stored) {
        if (draft == null) draft = stored
    }

    val cfg = draft
    if (cfg == null) {
        Scaffold(topBar = { TopAppBar(title = { Text("Config") }) }) { padding ->
            Text("loading…", modifier = Modifier.padding(padding).padding(16.dp))
        }
        return
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Config") }) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(onClick = onBack, modifier = Modifier.weight(1f)) { Text("Back") }
                Button(
                    onClick = {
                        viewModel.saveConfig(cfg)
                        scope.launch { snackbarHostState.showSnackbar("config saved") }
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Save") }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Target mode", style = MaterialTheme.typography.titleMedium)

            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(
                    selected = cfg.mode == TargetMode.SINGLE,
                    onClick = { draft = cfg.copy(mode = TargetMode.SINGLE) }
                )
                Text("Single target")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(
                    selected = cfg.mode == TargetMode.PER_ACCOUNT,
                    onClick = { draft = cfg.copy(mode = TargetMode.PER_ACCOUNT) }
                )
                Text("Per-account (derived)")
            }

            if (cfg.mode == TargetMode.SINGLE) {
                OutlinedTextField(
                    value = cfg.targetEmail,
                    onValueChange = { draft = cfg.copy(targetEmail = it) },
                    label = { Text("Target email") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                OutlinedTextField(
                    value = cfg.firstmailDomain,
                    onValueChange = { draft = cfg.copy(firstmailDomain = it) },
                    label = { Text("Firstmail domain") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Text("Workers: ${cfg.workers}", style = MaterialTheme.typography.titleMedium)
            Slider(
                value = cfg.workers.toFloat(),
                onValueChange = { draft = cfg.copy(workers = it.toInt()) },
                valueRange = 1f..5f,
                steps = 3
            )

            Text(
                "Delay: ${cfg.delayMin}–${cfg.delayMax}s",
                style = MaterialTheme.typography.titleMedium
            )
            androidx.compose.material3.RangeSlider(
                value = cfg.delayMin.toFloat()..cfg.delayMax.toFloat(),
                onValueChange = { range ->
                    draft = cfg.copy(
                        delayMin = range.start.toInt().coerceAtLeast(1),
                        delayMax = range.endInclusive.toInt().coerceAtMost(15)
                    )
                },
                valueRange = 1f..15f
            )

            Text("Retry max: ${cfg.retryMax}", style = MaterialTheme.typography.titleMedium)
            Slider(
                value = cfg.retryMax.toFloat(),
                onValueChange = { draft = cfg.copy(retryMax = it.toInt()) },
                valueRange = 1f..5f,
                steps = 3
            )

            Text("Proxies (round-robin per account)", style = MaterialTheme.typography.titleMedium)
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.heightIn(max = 220.dp)
            ) {
                cfg.proxies.forEachIndexed { index, proxy ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = proxy,
                            onValueChange = { value ->
                                draft = cfg.copy(
                                    proxies = cfg.proxies.toMutableList().also { it[index] = value }
                                )
                            },
                            label = { Text("host:port") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                draft = cfg.copy(proxies = cfg.proxies.filterIndexed { i, _ -> i != index })
                            }
                        ) { Text("✕") }
                    }
                }
                TextButton(onClick = { draft = cfg.copy(proxies = cfg.proxies + "") }) {
                    Text("+ Add proxy")
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Auto-confirm via IMAP", modifier = Modifier.weight(1f))
                Switch(
                    checked = cfg.autoConfirm,
                    onCheckedChange = { draft = cfg.copy(autoConfirm = it) }
                )
            }

            AnimatedVisibility(visible = cfg.autoConfirm) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = cfg.imapHost,
                        onValueChange = { draft = cfg.copy(imapHost = it) },
                        label = { Text("IMAP host") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = cfg.imapPort.toString(),
                        onValueChange = { value ->
                            draft = cfg.copy(imapPort = value.filter { it.isDigit() }.toIntOrNull() ?: 993)
                        },
                        label = { Text("IMAP port") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = cfg.imapUser,
                        onValueChange = { draft = cfg.copy(imapUser = it) },
                        label = { Text("IMAP user") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = cfg.imapPass,
                        onValueChange = { draft = cfg.copy(imapPass = it) },
                        label = { Text("IMAP password") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

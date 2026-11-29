package com.app.mailchanger.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.app.mailchanger.data.model.Account
import com.app.mailchanger.data.parser.AccountParser
import com.app.mailchanger.data.parser.InputFormat
import com.app.mailchanger.viewmodel.MainViewModel

private const val MAX_ERROR_CHIPS = 5

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InputScreen(
    viewModel: MainViewModel,
    onOpenConfig: () -> Unit,
    onRun: (List<Account>) -> Unit
) {
    val context = LocalContext.current
    var modeIndex by rememberSaveable { mutableStateOf(0) } // 0 = paste, 1 = file
    var rawText by rememberSaveable { mutableStateOf("") }

    val parsed = remember(rawText) { AccountParser.parse(rawText) }

    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()?.let { rawText = it }
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Mail Changer") }) },
        bottomBar = {
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onOpenConfig,
                    modifier = Modifier.weight(1f)
                ) { Text("Config") }
                Button(
                    onClick = { onRun(parsed.accounts) },
                    enabled = parsed.accounts.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                ) { Text("Run (${parsed.accounts.size})") }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = modeIndex == 0,
                    onClick = { modeIndex = 0 },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
                ) { Text("Paste") }
                SegmentedButton(
                    selected = modeIndex == 1,
                    onClick = { modeIndex = 1 },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
                ) { Text("File") }
            }

            if (modeIndex == 0) {
                OutlinedTextField(
                    value = rawText,
                    onValueChange = { rawText = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(280.dp),
                    placeholder = {
                        Text(
                            "email | password | totp_secret\nemail:password",
                            style = TextStyle(fontFamily = FontFamily.Monospace)
                        )
                    },
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions.Default,
                    minLines = 10
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Pick a .txt file from device storage",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Button(onClick = { fileLauncher.launch(arrayOf("text/plain", "text/*")) }) {
                        Text("Open document…")
                    }
                    if (rawText.isNotEmpty()) {
                        Text(
                            "${parsed.accounts.size} account(s) loaded from file",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            val formatLabel = when (parsed.format) {
                InputFormat.FORMAT_A -> "Format A — ${parsed.accounts.size} accounts"
                InputFormat.FORMAT_B -> "Format B — ${parsed.accounts.size} accounts"
                null -> null
            }
            if (formatLabel != null) {
                AssistChip(onClick = {}, label = { Text(formatLabel) })
            }

            parsed.errors.take(MAX_ERROR_CHIPS).forEach { error ->
                AssistChip(
                    onClick = {},
                    label = { Text("Line ${error.lineNumber}: ${error.reason}") },
                    colors = androidx.compose.material3.AssistChipDefaults.assistChipColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                )
            }
            if (parsed.errors.size > MAX_ERROR_CHIPS) {
                Text(
                    "+${parsed.errors.size - MAX_ERROR_CHIPS} more malformed lines",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                "Format A: email | password | totp_secret   ·   Format B: email:password[:2fa]",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

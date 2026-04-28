package com.auctorserv.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
fun ServerScreen(viewModel: MainViewModel) {
    val serverState by viewModel.serverUiState.collectAsState()
    val modelLoadState by viewModel.modelLoadState.collectAsState()
    val serverLog by viewModel.serverLog.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // ── Status card ────────────────────────────────────────────────────────
        ServerStatusCard(serverState)

        // ── Connection info ─────────────────────────────────────────────────────
        if (serverState.serverStatus == ServerStatus.RUNNING) {
            ConnectionInfoCard(serverState)
        }

        // ── Model status ───────────────────────────────────────────────────────
        ModelStatusCard(modelLoadState)

        // ── Controls ───────────────────────────────────────────────────────────
        ServerControlsCard(
            serverState = serverState,
            onStart = { port -> viewModel.startServer(port) },
            onStop = { viewModel.stopServer() }
        )

        // ── Error display ──────────────────────────────────────────────────────
        serverState.serverError?.let { err ->
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                )
            ) {
                Text(
                    text = "Error: $err",
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        // ── Request log ─────────────────────────────────────────────────────
        RequestLogCard(
            entries = serverLog,
            onClear = { viewModel.clearServerLog() }
        )
    }
}

@Composable
private fun RequestLogCard(entries: List<String>, onClear: () -> Unit) {
    val listState = rememberLazyListState()

    LaunchedEffect(entries.size) {
        if (entries.isNotEmpty()) {
            listState.animateScrollToItem(entries.size - 1)
        }
    }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Request Log",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(onClick = onClear, enabled = entries.isNotEmpty()) {
                    Text("Clear")
                }
            }
            if (entries.isEmpty()) {
                Text(
                    "No requests yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                ) {
                    items(entries) { entry ->
                        Text(
                            text = entry,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerStatusCard(state: ServerUiState) {
    val indicatorColor by animateColorAsState(
        targetValue = when (state.serverStatus) {
            ServerStatus.RUNNING -> Color(0xFF34A853)
            ServerStatus.STARTING -> Color(0xFFFBBC04)
            ServerStatus.ERROR -> MaterialTheme.colorScheme.error
            ServerStatus.STOPPED -> Color(0xFF9AA0A6)
        },
        label = "statusColor"
    )

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.serverStatus == ServerStatus.STARTING) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .background(indicatorColor, CircleShape)
                )
            }
            Column {
                Text(
                    text = when (state.serverStatus) {
                        ServerStatus.RUNNING -> "Server Running"
                        ServerStatus.STARTING -> "Starting…"
                        ServerStatus.ERROR -> "Error"
                        ServerStatus.STOPPED -> "Server Stopped"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "OpenAI-compatible REST API",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ConnectionInfoCard(state: ServerUiState) {
    val clipboard = LocalClipboardManager.current
    val baseUrl = "http://${state.localIp}:${state.port}"

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Connection Details", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

            LabeledValue("Base URL", baseUrl) {
                clipboard.setText(AnnotatedString(baseUrl))
            }
            LabeledValue("Chat endpoint", "$baseUrl/v1/chat/completions")
            LabeledValue("Models endpoint", "$baseUrl/v1/models")

            Spacer(Modifier.height(4.dp))
            Text(
                text = "Configure any OpenAI-compatible client with this base URL. No API key is required.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun LabeledValue(label: String, value: String, onCopy: (() -> Unit)? = null) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
        }
        if (onCopy != null) {
            IconButton(onClick = onCopy) {
                Icon(Icons.Default.ContentCopy, contentDescription = "Copy $label", modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun ModelStatusCard(state: ModelLoadState) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.status == ModelLoadStatus.LOADING) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            Column {
                Text(
                    text = "Active Model",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = when (state.status) {
                        ModelLoadStatus.IDLE -> "No model loaded — go to Models tab to load one"
                        ModelLoadStatus.LOADING -> "Loading…"
                        ModelLoadStatus.READY -> state.loadedModelId ?: "Ready"
                        ModelLoadStatus.ERROR -> "Error: ${state.error}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.status == ModelLoadStatus.ERROR)
                        MaterialTheme.colorScheme.error
                    else
                        MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ServerControlsCard(
    serverState: ServerUiState,
    onStart: (Int) -> Unit,
    onStop: () -> Unit
) {
    var portText by remember { mutableStateOf(serverState.port.toString()) }
    val portValid = portText.toIntOrNull()?.let { it in 1024..65535 } == true

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Server Controls", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

            OutlinedTextField(
                value = portText,
                onValueChange = { portText = it.filter { c -> c.isDigit() }.take(5) },
                label = { Text("Port") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                enabled = serverState.serverStatus == ServerStatus.STOPPED,
                isError = !portValid && portText.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onStart(portText.toIntOrNull() ?: 1234) },
                    enabled = serverState.serverStatus == ServerStatus.STOPPED && portValid,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(" Start")
                }

                Button(
                    onClick = onStop,
                    enabled = serverState.serverStatus == ServerStatus.RUNNING,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(" Stop")
                }
            }
        }
    }
}

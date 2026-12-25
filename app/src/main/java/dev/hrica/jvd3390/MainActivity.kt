package dev.hrica.jvd3390

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.hrica.jvd3390.ui.theme.JVD3390Theme
import kotlinx.coroutines.launch

/**
 * Configuration activity: the APK contains no credentials, so the user enters
 * the Tuya Access ID/Secret, device ID and endpoint here. Saving reschedules
 * the periodic refresh and updates the widget.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            JVD3390Theme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    SettingsScreen(modifier = Modifier.padding(innerPadding))
                }
            }
        }
    }
}

@Composable
fun SettingsScreen(modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()

    var clientId by remember { mutableStateOf("") }
    var clientSecret by remember { mutableStateOf("") }
    var deviceId by remember { mutableStateOf("") }
    var endpoint by remember { mutableStateOf(TuyaSettingsStore.DEFAULT_ENDPOINT) }
    var refreshInput by remember { mutableStateOf(DEFAULT_REFRESH_MINUTES.toString()) }
    val refreshMinutes = refreshInput.toLongOrNull() ?: 0L
    val refreshIntervalValid = refreshMinutes >= MIN_REFRESH_MINUTES
    var status by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var snapshot by remember { mutableStateOf<WeatherSnapshot?>(null) }
    var savedConfig by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        TuyaSettingsStore.getConfig(context)?.let { config ->
            clientId = config.clientId
            clientSecret = config.clientSecret
            deviceId = config.deviceId
            endpoint = config.endpoint
            refreshInput = config.refreshMinutes.toString()
            savedConfig = true
        }
        snapshot = TuyaSettingsStore.snapshotJson(context)
            ?.let { runCatching { parseSnapshotJson(it) }.getOrNull() }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Jasněna Vláhová Design\nWeather Station",
            style = MaterialTheme.typography.headlineSmall,
        )

        OutlinedTextField(
            value = clientId,
            onValueChange = { clientId = it },
            label = { Text("Access ID / Client ID") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = clientSecret,
            onValueChange = { clientSecret = it },
            label = { Text("Access Secret") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = deviceId,
            onValueChange = { deviceId = it },
            label = { Text("Device ID") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = endpoint,
            onValueChange = { endpoint = it },
            label = { Text("API endpoint") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = refreshInput,
            onValueChange = { input ->
                refreshInput = input.filter { it.isDigit() }.take(6)
            },
            label = { Text("Refresh interval (minutes, minimum $MIN_REFRESH_MINUTES)") },
            singleLine = true,
            isError = !refreshIntervalValid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        if (!refreshIntervalValid) {
            Text(
                text = "Enter at least $MIN_REFRESH_MINUTES minutes; WorkManager cannot schedule shorter periodic intervals.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = {
                    scope.launch {
                        status = "Testing connection…"
                        statusIsError = false
                        val client = TuyaClient(
                            context,
                            TuyaConfig(
                                clientId = clientId.trim(),
                                clientSecret = clientSecret.trim(),
                                endpoint = endpoint.trim().ifEmpty { TuyaSettingsStore.DEFAULT_ENDPOINT },
                                deviceId = deviceId.trim(),
                            ),
                        )
                        client.testConnection()
                            .onSuccess {
                                val props = it.optJSONObject("result")?.optJSONArray("properties")
                                val parsed = WeatherSnapshot.parse(props)
                                snapshot = parsed
                                status = "Connected. Indoor ${parsed.indoor.temperature ?: "–"}° / " +
                                    "${parsed.indoor.humidity ?: "–"}%"
                            }
                            .onFailure { e ->
                                statusIsError = true
                                status = e.message ?: "Connection failed"
                            }
                    }
                },
                enabled = clientId.isNotBlank() && clientSecret.isNotBlank() && deviceId.isNotBlank(),
            ) { Text("Test connection") }
            Button(
                onClick = {
                    scope.launch {
                        if (!refreshIntervalValid) {
                            status = "Refresh interval must be at least $MIN_REFRESH_MINUTES minutes."
                            statusIsError = true
                            return@launch
                        }
                        val config = TuyaConfig(
                            clientId = clientId.trim(),
                            clientSecret = clientSecret.trim(),
                            endpoint = endpoint.trim().ifEmpty { TuyaSettingsStore.DEFAULT_ENDPOINT },
                            deviceId = deviceId.trim(),
                            refreshMinutes = refreshMinutes,
                        )
                        TuyaSettingsStore.saveConfig(context, config)
                        TuyaWidgetWorker.onConfigSaved(context, config)
                        updateAllWeatherWidgets(context)
                        TuyaWidgetWorker.refreshNow(context)
                        refreshInput = config.refreshMinutes.toString()
                        savedConfig = true
                        status = "Saved. Refreshing every ${formatRefreshInterval(config.refreshMinutes)}."
                        statusIsError = false
                    }
                },
                enabled = clientId.isNotBlank() && clientSecret.isNotBlank() && deviceId.isNotBlank() && refreshIntervalValid,
            ) { Text("Save") }
        }

        snapshot?.let { s ->
            Column {
                Text("Last data", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("Indoor: ${s.indoor.temperature ?: "–"}° / ${s.indoor.humidity ?: "–"}%")
                Text("Outdoor 1: ${s.outdoor1.temperature ?: "–"}° / ${s.outdoor1.humidity ?: "–"}%")
                Text("Outdoor 2: ${s.outdoor2.temperature ?: "–"}° / ${s.outdoor2.humidity ?: "–"}%")
                Text("Outdoor 3: ${s.outdoor3.temperature ?: "–"}° / ${s.outdoor3.humidity ?: "–"}%")
            }
        }

        status?.let {
            Text(
                text = it,
                style = if (statusIsError) MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.error)
                else MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
fun SettingsPreview() {
    JVD3390Theme {
        SettingsScreen()
    }
}
package com.garfiec.librechat.feature.agents.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.garfiec.librechat.core.network.api.NostromoObjectivesApi
import com.garfiec.librechat.core.ui.components.AdaptiveOutlinedButton
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.koin.compose.koinInject

/** On-demand, authenticated readback. Missing values remain unknown. */
@Composable
internal fun NostromoHostStatusView() {
    val api: NostromoObjectivesApi = koinInject()
    var generation by remember { mutableIntStateOf(0) }
    var resources by remember { mutableStateOf<JsonObject?>(null) }
    var provider by remember { mutableStateOf<JsonObject?>(null) }
    var loading by remember { mutableStateOf(false) }
    fun value(obj: JsonObject?, key: String) = (obj?.get(key) as? JsonPrimitive)?.content ?: "UNKNOWN"
    LaunchedEffect(generation) {
        if (generation == 0) return@LaunchedEffect
        loading = true
        resources = null
        provider = null
        try {
            try { resources = api.hostResources() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { resources = null }
            try { provider = api.providerLifecycle() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { provider = null }
        } finally { loading = false }
    }
    Column {
        Text("Estado del Lenovo y conexión Luna")
        AdaptiveOutlinedButton(enabled = !loading, onClick = { generation++ }) { Text("Consultar estado") }
        if (generation > 0) {
            Text("Recursos: ${value(resources, "status")} · ${value(resources, "reason")}")
            Text("CPU: ${value(resources, "cpuUsedPct")} % · RAM disponible: ${value(resources, "availableBytes")} B")
            Text("Temperatura: ${value(resources, "tempC")} °C · ${value(resources, "observedAt")}")
            Text("Proveedor Luna: ${value(provider, "status")}")
        }
    }
}

package com.garfiec.librechat.feature.agents.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.garfiec.librechat.core.network.api.NostromoObjectivesApi
import com.garfiec.librechat.core.ui.components.AdaptiveOutlinedButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import org.koin.compose.koinInject

internal data class NostromoAgreementViewData(
    val phase: String, val revision: Int, val version: Int? = null,
    val hash: String? = null, val objective: String? = null,
    val expected: String? = null, val risk: String? = null, val sourceMessage: String? = null,
    val argumentHash: String? = null, val criteria: List<String> = emptyList(),
    val capabilities: List<String> = emptyList(), val agentMode: Boolean = false,
)

/** Reject unbound or malformed plans. A readback never grants execution. */
internal fun projectNostromoAgreement(json: JsonObject, conversation: String): NostromoAgreementViewData? {
    fun value(obj: JsonObject, key: String) = (obj[key] as? JsonPrimitive)?.content
    if ((json["ok"] as? JsonPrimitive)?.booleanOrNull != true ||
        (json["authority"] as? JsonPrimitive)?.booleanOrNull != false) return null
    val revision = (json["revision"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 } ?: return null
    val phase = value(json, "phase") ?: return null
    if (phase == "NONE") return if (revision == 0) NostromoAgreementViewData(phase, revision) else null
    if (phase !in setOf("PREVIEWED", "AGREED")) return null
    val plan = json["plan"] as? JsonObject ?: return null
    if (value(plan, "conversation_ref") != conversation ||
        value(plan, "schema") != "nostromo.objective.handoff.v1") return null
    val version = (plan["plan_version"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 } ?: return null
    val hash = value(plan, "plan_hash")?.takeIf { Regex("[a-f0-9]{64}").matches(it) } ?: return null
    val objective = value(plan, "objective")?.takeIf { it.length in 1..4096 } ?: return null
    val expected = value(plan, "expected_result")?.takeIf { it.length in 1..2048 } ?: return null
    val risk = value(plan, "risk")?.takeIf { it in setOf("R0", "R1", "R2", "R3", "R4") } ?: return null
    val refs = (plan["context_refs"] as? kotlinx.serialization.json.JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { ref -> ref.startsWith("nostromo.message:") } }
    val source = refs?.singleOrNull()?.removePrefix("nostromo.message:")
    val argumentHash = (plan["context_refs"] as? kotlinx.serialization.json.JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { ref -> ref.startsWith("nostromo.args.sha256:") } }
        ?.singleOrNull()?.removePrefix("nostromo.args.sha256:")
    val criteria = (plan["acceptance_criteria"] as? kotlinx.serialization.json.JsonArray)
        ?.takeIf { it.size <= 32 }?.mapNotNull { item ->
            val row = item as? JsonObject ?: return@mapNotNull null
            val id = value(row, "criterion_id") ?: return@mapNotNull null
            val predicate = value(row, "predicate_ref") ?: return@mapNotNull null
            if (id.length > 128 || predicate.length > 200) null else "$id · $predicate"
        }.orEmpty()
    val capabilities = (plan["capability_refs"] as? kotlinx.serialization.json.JsonArray)
        ?.takeIf { it.size <= 32 }?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf { ref -> ref.length <= 128 } }.orEmpty()
    val agentMode = (plan["context_refs"] as? kotlinx.serialization.json.JsonArray)
        ?.count { (it as? JsonPrimitive)?.content == "nostromo.execution:agent" } == 1
    return NostromoAgreementViewData(phase, revision, version, hash, objective, expected, risk, source, argumentHash, criteria, capabilities, agentMode)
}

@Composable
internal fun NostromoAgreementView(conversation: String) {
    val api: NostromoObjectivesApi = koinInject()
    var generation by remember(conversation) { mutableIntStateOf(0) }
    var plan by remember(conversation) { mutableStateOf<NostromoAgreementViewData?>(null) }
    var error by remember(conversation) { mutableStateOf(false) }
    var busy by remember(conversation) { mutableStateOf(false) }
    var execution by remember(conversation, plan?.hash) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(conversation, generation) {
        plan = null
        error = false
        busy = true
        try {
            plan = projectNostromoAgreement(api.agreement(conversation), conversation)
            error = plan == null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = true
        } finally {
            busy = false
        }
    }
    Column {
        Text("Acuerdo y plan")
        if (error) Text("Acuerdo no disponible. Comprueba la sesión y la conexión.")
        plan?.let { current ->
            Text("Estado: ${current.phase} · revisión ${current.revision}")
            current.objective?.let { Text(it) }
            current.expected?.let { Text("Resultado esperado: $it") }
            current.risk?.let { Text("Riesgo: $it") }
            if (current.criteria.isNotEmpty()) {
                Text("Plan Graph · criterios")
                current.criteria.forEachIndexed { index, criterion -> Text("${index + 1}. $criterion") }
            }
            if (current.capabilities.isNotEmpty()) Text("Capacidades: ${current.capabilities.joinToString()}")
            if (current.phase == "AGREED" && current.version != null && current.hash != null) {
                Text("Active Flow · acuerdo confirmado")
                execution?.let { Text(it) }
                AdaptiveOutlinedButton(enabled = !busy, onClick = {
                    if (!busy) scope.launch {
                        busy = true
                        try {
                            val result = api.execution(conversation, current.version, current.hash)
                            val authority = (result["authority"] as? JsonPrimitive)?.booleanOrNull
                            val status = (result["status"] as? JsonPrimitive)?.content
                            val ref = (result["receiptRef"] as? JsonPrimitive)?.content
                            execution = if (authority == false && status == "VERIFIED" &&
                                ref != null && Regex("nostromo-receipt:[a-f0-9]{64}").matches(ref))
                                "VERIFIED · $ref" else "Resultado no verificado."
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { execution = "Lectura no disponible." }
                        finally { busy = false }
                    }
                }) { Text("Leer resultado persistido") }
            }
            if (current.phase == "PREVIEWED" && current.version != null && current.hash != null) {
                AdaptiveOutlinedButton(enabled = !busy, onClick = {
                    if (!busy) scope.launch {
                        busy = true
                        try {
                            val result = projectNostromoAgreement(
                                api.confirm(conversation, current.version, current.hash, current.revision), conversation,
                            )
                            if (result == null || result.phase != "AGREED" || result.hash != current.hash) {
                                error = true
                                plan = null
                            } else plan = result
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            error = true
                            plan = null
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("Confirmar este acuerdo") }
                Text("La confirmación no ejecuta tareas ni concede permisos R2.")
            }
        }
        NostromoAgentReadView(conversation, plan?.revision) { generation++ }
        NostromoR2View(conversation, plan?.revision) { generation++ }
        NostromoProcessControlView(conversation, plan?.revision) { generation++ }
        AdaptiveOutlinedButton(enabled = !busy, onClick = { generation++ }) { Text("Actualizar acuerdo") }
    }
}

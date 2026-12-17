package com.garfiec.librechat.feature.agents.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import com.garfiec.librechat.core.model.Message
import com.garfiec.librechat.core.network.api.MessagesApi
import com.garfiec.librechat.core.network.api.NostromoObjectivesApi
import com.garfiec.librechat.core.network.api.isNostromoConversationId
import com.garfiec.librechat.core.ui.components.AdaptiveOutlinedButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*
import okio.ByteString.Companion.encodeUtf8
import org.koin.compose.koinInject
import kotlin.time.Clock

internal data class AgentReadSpec(
    val text: String, val objective: String, val tool: String, val canonicalArgs: String,
) {
    val hash: String get() = canonicalArgs.encodeUtf8().sha256().hex()
}

private val agentReads = listOf(
    AgentReadSpec("Consulta el estado del MCP de NOSTROMO mediante AgentClient",
        "Consultar el estado del MCP NOSTROMO", "nostromo_estado", "{}"),
    AgentReadSpec("Lista las tareas de NOSTROMO mediante AgentClient",
        "Listar tareas recientes del agente NOSTROMO", "nostromo_tarea_listar", """{"limit":20}"""),
    AgentReadSpec("Lista los procesos propios de NOSTROMO mediante AgentClient",
        "Listar procesos propios de NOSTROMO", "nostromo_proceso_listar", """{"limit":8}"""),
    AgentReadSpec("Lista el directorio del proyecto NOSTROMO mediante AgentClient",
        "Listar directorio del proyecto NOSTROMO", "nostromo_directorio_listar",
        """{"directory":"/home/elkakas314/librechat/vx","maxEntries":20}"""),
    AgentReadSpec("Inspecciona el estado de Git de NOSTROMO mediante AgentClient",
        "Inspeccionar Git del proyecto NOSTROMO", "nostromo_git_inspeccionar",
        """{"cwd":"/home/elkakas314/librechat/vx"}"""),
)

internal fun agentReadTurn(messages: List<Message>, conversation: String): Pair<String, AgentReadSpec>? {
    val turn = latestNostromoUserMessage(messages, conversation) ?: return null
    if (!isNostromoConversationId(turn.messageId) || turn.isUserSubmitted == false ||
        !turn.files.isNullOrEmpty() || !turn.attachments.isNullOrEmpty()) return null
    val spec = agentReads.singleOrNull { it.text == turn.text } ?: return null
    return turn.messageId to spec
}

internal fun agentReadPresentation(json: JsonObject, spec: AgentReadSpec): String? {
    fun value(key: String) = (json[key] as? JsonPrimitive)?.content
    if ((json["ok"] as? JsonPrimitive)?.booleanOrNull != true ||
        (json["authority"] as? JsonPrimitive)?.booleanOrNull != false ||
        value("phase") !in setOf("PREVIEWED", "CONFIRMED") ||
        value("toolId") != spec.tool || value("argsHash") != spec.hash ||
        json["args"] != Json.parseToJsonElement(spec.canonicalArgs) ||
        ((json["expiresAtMs"] as? JsonPrimitive)?.longOrNull ?: 0L) <= Clock.System.now().toEpochMilliseconds()) return null
    return value("presentationRef")?.takeIf {
        it.startsWith("nostromo-argument:") && isNostromoConversationId(it.removePrefix("nostromo-argument:"))
    }
}

/** Fixed read-only agent request. The server independently resolves the saved turn. */
@Composable
internal fun NostromoAgentReadView(conversation: String, revision: Int?, onAgreementChanged: () -> Unit) {
    val api: NostromoObjectivesApi = koinInject()
    val messages: MessagesApi = koinInject()
    val scope = rememberCoroutineScope()
    var turn by remember(conversation) { mutableStateOf<Pair<String, AgentReadSpec>?>(null) }
    var plan by remember(conversation) { mutableStateOf<NostromoAgreementViewData?>(null) }
    var presentation by remember(conversation) { mutableStateOf<String?>(null) }
    var busy by remember(conversation) { mutableStateOf(false) }
    var attempted by remember(conversation) { mutableStateOf(false) }
    var result by remember(conversation) { mutableStateOf<String?>(null) }
    var generation by remember(conversation) { mutableIntStateOf(0) }
    LaunchedEffect(conversation, revision, generation) {
        turn = null; plan = null; presentation = null
        try {
            turn = agentReadTurn(messages.getMessagesOnce(conversation), conversation)
            plan = projectNostromoAgreement(api.agreement(conversation), conversation)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { result = "Lectura no disponible." }
    }
    fun step(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { result = "Resultado no verificado. Consulta el receipt sin repetir." }
            finally { busy = false }
        }
    }
    val (source, spec) = turn ?: return
    val current = plan ?: return
    val bound = current.sourceMessage == source && current.risk == "R0" && current.agentMode &&
        current.objective == spec.objective && current.capabilities == listOf(spec.tool) &&
        current.argumentHash == spec.hash
    Column {
        Text("AgentClient · ${spec.tool}")
        result?.let { Text(it) }
        if (!bound && !attempted) {
            AdaptiveOutlinedButton(enabled = !busy, onClick = { step {
                val r = api.externalPreview(conversation, source, current.revision)
                if ((r["ok"] as? JsonPrimitive)?.booleanOrNull == true &&
                    (r["phase"] as? JsonPrimitive)?.content == "PREVIEWED") onAgreementChanged()
                else result = "Vista previa rechazada."
            } }) { Text("Preparar lectura del agente") }
        }
        if (bound && current.version != null && current.hash != null) {
            val version = current.version
            val hash = current.hash
            if (current.phase == "PREVIEWED" && !attempted) {
                AdaptiveOutlinedButton(enabled = !busy, onClick = { step {
                    val agreed = projectNostromoAgreement(api.confirm(conversation, version, hash, current.revision), conversation)
                    if (agreed?.phase == "AGREED" && agreed.hash == hash) onAgreementChanged()
                    else result = "Acuerdo no confirmado."
                } }) { Text("Confirmar lectura del agente") }
            }
            if (current.phase == "AGREED" && !attempted) {
                if (presentation == null) AdaptiveOutlinedButton(enabled = !busy, onClick = { step {
                    presentation = agentReadPresentation(api.agentReadStep(conversation, "prepare", source, version, hash), spec)
                    if (presentation == null) result = "Argumentos no verificables."
                } }) { Text("Revisar argumentos") }
                val ref = presentation
                if (ref != null) {
                    Text("${spec.tool} · ${spec.canonicalArgs} · SHA-256 ${spec.hash}")
                    AdaptiveOutlinedButton(enabled = !busy, onClick = { step {
                        val confirmation = api.agentReadStep(conversation, "confirm", source, version, hash, ref, spec.hash)
                        if ((confirmation["ok"] as? JsonPrimitive)?.booleanOrNull != true ||
                            (confirmation["authority"] as? JsonPrimitive)?.booleanOrNull != false ||
                            (confirmation["phase"] as? JsonPrimitive)?.content != "CONFIRMED" ||
                            (confirmation["presentationRef"] as? JsonPrimitive)?.content != ref) {
                            result = "Confirmación rechazada."
                        } else {
                            attempted = true
                            val r = api.agentReadStep(conversation, "execute", source, version, hash)
                            val receipt = (r["receiptRef"] as? JsonPrimitive)?.content
                            result = if ((r["authority"] as? JsonPrimitive)?.booleanOrNull == false &&
                                (r["status"] as? JsonPrimitive)?.content == "VERIFIED" &&
                                (r["sourceUserMessageId"] as? JsonPrimitive)?.content == source &&
                                receipt != null && Regex("nostromo-receipt:[a-f0-9]{64}").matches(receipt))
                                "Resultado: $receipt. " + projectAgentReadResult(r, spec)
                                else "Resultado no verificado."
                        }
                    } }) { Text("Confirmar y consultar con AgentClient") }
                }
            }
        }
    }
}

/** Return only the bounded projection supplied by the existing read route. */
internal fun projectAgentReadResult(json: JsonObject, spec: AgentReadSpec): String {
    fun value(key: String) = (json[key] as? JsonPrimitive)?.content
    return when (spec.tool) {
        "nostromo_estado" -> if (value("mcpLive") == "true") "MCP operativo." else "MCP sin verificar."
        "nostromo_git_inspeccionar" -> if (value("gitRead") == "true" &&
            value("head")?.matches(Regex("[a-f0-9]{40,64}")) == true)
            "HEAD ${value("head")} · rama ${value("branch")} · cambios ${value("dirty")}"
            else "Git sin verificar."
        "nostromo_directorio_listar" -> {
            val entries = json["entries"] as? JsonArray
            if (value("directoryRead") == "true" && entries != null && entries.size <= 20)
                entries.joinToString { (it as? JsonPrimitive)?.content?.take(255).orEmpty() }
            else "Directorio sin verificar."
        }
        else -> {
            val observation = json["observation"] as? JsonObject
            val key = if (spec.tool == "nostromo_tarea_listar") "taskRead" else "processRead"
            if ((observation?.get(key) as? JsonPrimitive)?.booleanOrNull == true) {
                val rows = observation?.get("items") as? JsonArray
                rows?.take(if (key == "taskRead") 20 else 8)?.joinToString("\n") { item ->
                    val row = item as? JsonObject
                    val job = (row?.get(if (key == "taskRead") "jobId" else "taskRef") as? JsonPrimitive)?.content
                    val state = (row?.get("status") as? JsonPrimitive)?.content
                    if (job != null && isNostromoConversationId(job)) "$job · ${state?.take(64).orEmpty()}" else "Estado desconocido"
                }.orEmpty()
            } else "Lectura sin verificar."
        }
    }
}

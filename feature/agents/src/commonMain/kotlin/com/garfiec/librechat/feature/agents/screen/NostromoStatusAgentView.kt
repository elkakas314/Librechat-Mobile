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

private val statusHash = "{}".encodeUtf8().sha256().hex()

internal fun statusAgentTurn(messages: List<Message>, conversation: String): String? {
    val turn = latestNostromoUserMessage(messages, conversation) ?: return null
    if (!isNostromoConversationId(turn.messageId) || turn.isUserSubmitted == false ||
        !turn.files.isNullOrEmpty() || !turn.attachments.isNullOrEmpty()) return null
    return turn.messageId.takeIf { turn.text == "Consulta el estado del MCP de NOSTROMO mediante AgentClient" }
}

internal fun statusPresentation(json: JsonObject): String? {
    fun value(key: String) = (json[key] as? JsonPrimitive)?.content
    if ((json["ok"] as? JsonPrimitive)?.booleanOrNull != true ||
        (json["authority"] as? JsonPrimitive)?.booleanOrNull != false ||
        value("phase") !in setOf("PREVIEWED", "CONFIRMED") ||
        value("toolId") != "nostromo_estado" || value("argsHash") != statusHash ||
        (json["args"] as? JsonObject)?.isEmpty() != true ||
        ((json["expiresAtMs"] as? JsonPrimitive)?.longOrNull ?: 0L) <= Clock.System.now().toEpochMilliseconds()) return null
    return value("presentationRef")?.takeIf {
        it.startsWith("nostromo-argument:") && isNostromoConversationId(it.removePrefix("nostromo-argument:"))
    }
}

/** Fixed read-only agent request. The server independently resolves the saved turn. */
@Composable
internal fun NostromoStatusAgentView(conversation: String, revision: Int?, onAgreementChanged: () -> Unit) {
    val api: NostromoObjectivesApi = koinInject()
    val messages: MessagesApi = koinInject()
    val scope = rememberCoroutineScope()
    var turn by remember(conversation) { mutableStateOf<String?>(null) }
    var plan by remember(conversation) { mutableStateOf<NostromoAgreementViewData?>(null) }
    var presentation by remember(conversation) { mutableStateOf<String?>(null) }
    var busy by remember(conversation) { mutableStateOf(false) }
    var attempted by remember(conversation) { mutableStateOf(false) }
    var result by remember(conversation) { mutableStateOf<String?>(null) }
    var generation by remember(conversation) { mutableIntStateOf(0) }
    LaunchedEffect(conversation, revision, generation) {
        turn = null; plan = null; presentation = null
        try {
            turn = statusAgentTurn(messages.getMessagesOnce(conversation), conversation)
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
    val source = turn ?: return
    val current = plan ?: return
    val bound = current.sourceMessage == source && current.risk == "R0" &&
        current.objective == "Consultar el estado del MCP NOSTROMO" &&
        current.capabilities == listOf("nostromo_estado") && current.argumentHash == statusHash
    Column {
        Text("AgentClient · lectura del estado MCP")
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
                    presentation = statusPresentation(api.statusAgentStep(conversation, "prepare", source, version, hash))
                    if (presentation == null) result = "Argumentos no verificables."
                } }) { Text("Revisar argumentos vacíos") }
                val ref = presentation
                if (ref != null) {
                    Text("nostromo_estado · {} · SHA-256 $statusHash")
                    AdaptiveOutlinedButton(enabled = !busy, onClick = { step {
                        val confirmation = api.statusAgentStep(conversation, "confirm", source, version, hash, ref, statusHash)
                        if ((confirmation["ok"] as? JsonPrimitive)?.booleanOrNull != true ||
                            (confirmation["authority"] as? JsonPrimitive)?.booleanOrNull != false ||
                            (confirmation["phase"] as? JsonPrimitive)?.content != "CONFIRMED" ||
                            (confirmation["presentationRef"] as? JsonPrimitive)?.content != ref) {
                            result = "Confirmación rechazada."
                        } else {
                            attempted = true
                            val r = api.statusAgentStep(conversation, "execute", source, version, hash)
                            val receipt = (r["receiptRef"] as? JsonPrimitive)?.content
                            result = if ((r["authority"] as? JsonPrimitive)?.booleanOrNull == false &&
                                (r["status"] as? JsonPrimitive)?.content == "VERIFIED" &&
                                (r["sourceUserMessageId"] as? JsonPrimitive)?.content == source &&
                                receipt != null && Regex("nostromo-receipt:[a-f0-9]{64}").matches(receipt))
                                "Resultado: $receipt. Comprueba el receipt persistido." else "Resultado no verificado."
                        }
                    } }) { Text("Confirmar y consultar con AgentClient") }
                }
            }
        }
    }
}

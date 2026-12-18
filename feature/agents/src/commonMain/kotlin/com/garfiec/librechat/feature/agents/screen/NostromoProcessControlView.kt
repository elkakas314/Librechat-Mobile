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
import com.garfiec.librechat.core.model.Message
import com.garfiec.librechat.core.network.api.MessagesApi
import com.garfiec.librechat.core.network.api.NostromoObjectivesApi
import com.garfiec.librechat.core.network.api.isNostromoConversationId
import com.garfiec.librechat.core.ui.components.AdaptiveOutlinedButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okio.ByteString.Companion.encodeUtf8
import org.koin.compose.koinInject
import kotlin.time.Clock
import kotlinx.serialization.json.longOrNull

/** An uncertain dispatch stays locked for its own user turn. A later turn
 * may prepare a distinct operation under the server's agreement gate. */
internal fun wasAttempted(messages: Set<String>, message: String?) = message != null && message in messages

internal data class ProcessControl(val message: String, val action: String, val job: String) {
    val objective: String get() = (if (action == "pause") "Pausar" else "Reanudar") + " tarea NOSTROMO $job"
    val hash: String get() = """{"action":"$action","jobId":"$job"}""".encodeUtf8().sha256().hex()
}

internal fun projectProcessControl(messages: List<Message>, conversation: String): ProcessControl? {
    val turn = latestNostromoUserMessage(messages, conversation) ?: return null
    if (!isNostromoConversationId(turn.messageId) || turn.isUserSubmitted == false ||
        !turn.files.isNullOrEmpty() || !turn.attachments.isNullOrEmpty()) return null
    val match = Regex("^(pausar|reanudar) tarea nostromo ([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})$", RegexOption.IGNORE_CASE)
        .matchEntire(turn.text) ?: return null
    return ProcessControl(turn.messageId, if (match.groupValues[1].lowercase() == "pausar") "pause" else "resume",
        match.groupValues[2].lowercase())
}

internal fun projectControlPresentation(json: JsonObject, expected: ProcessControl): String? {
    fun str(obj: JsonObject, key: String) = (obj[key] as? JsonPrimitive)?.content
    if ((json["ok"] as? JsonPrimitive)?.booleanOrNull != true ||
        (json["authority"] as? JsonPrimitive)?.booleanOrNull != false ||
        str(json, "phase") != "PREVIEWED" || str(json, "toolId") != "nostromo_proceso_controlar" ||
        str(json, "argsHash") != expected.hash ||
        ((json["expiresAtMs"] as? JsonPrimitive)?.longOrNull ?: 0L) <= Clock.System.now().toEpochMilliseconds()) return null
    val args = json["args"] as? JsonObject ?: return null
    if (args.keys != setOf("action", "jobId") || str(args, "action") != expected.action ||
        str(args, "jobId") != expected.job) return null
    return str(json, "presentationRef")?.takeIf {
        it.startsWith("nostromo-argument:") && isNostromoConversationId(it.removePrefix("nostromo-argument:"))
    }
}

/** Every transition requires an explicit user action. Recovery never dispatches. */
@Composable
internal fun NostromoProcessControlView(conversation: String, revision: Int?, onAgreementChanged: () -> Unit) {
    val api: NostromoObjectivesApi = koinInject()
    val messages: MessagesApi = koinInject()
    val scope = rememberCoroutineScope()
    var generation by remember(conversation) { mutableIntStateOf(0) }
    var control by remember(conversation) { mutableStateOf<ProcessControl?>(null) }
    var plan by remember(conversation) { mutableStateOf<NostromoAgreementViewData?>(null) }
    var ref by remember(conversation) { mutableStateOf<String?>(null) }
    var busy by remember(conversation) { mutableStateOf(false) }
    var attemptedMessages by remember(conversation) { mutableStateOf(emptySet<String>()) }
    var result by remember(conversation) { mutableStateOf<String?>(null) }
    LaunchedEffect(conversation, revision, generation) {
        control = null
        plan = null
        ref = null
        try {
            control = projectProcessControl(messages.getMessagesOnce(conversation), conversation)
            plan = projectNostromoAgreement(api.agreement(conversation), conversation)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { result = "Control no disponible." }
    }
    fun step(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { result = "Estado no verificado. Consulta el resultado sin repetir." }
            finally { busy = false }
        }
    }
    val c = control ?: return
    val p = plan ?: return
    val attempted = wasAttempted(attemptedMessages, c.message)
    val bound = p.sourceMessage == c.message && p.objective == c.objective &&
        p.risk == "R2" && p.argumentHash == c.hash
    Column {
        Text("Control de proceso propio · ${c.action} · ${c.job}")
        result?.let { Text(it) }
        if (!bound && !attempted) {
            AdaptiveOutlinedButton(enabled = !busy, onClick = { step {
                val r = api.controlPreview(conversation, c.message, p.revision)
                if ((r["ok"] as? JsonPrimitive)?.booleanOrNull == true &&
                    (r["phase"] as? JsonPrimitive)?.content == "PREVIEWED") {
                    generation++
                    onAgreementChanged()
                } else result = "Vista previa rechazada."
            } }) { Text("Preparar control") }
        }
        if (bound && p.version != null && p.hash != null) {
            val version = p.version
            val hash = p.hash
            if (p.phase == "PREVIEWED" && !attempted) {
                AdaptiveOutlinedButton(enabled = !busy, onClick = { step {
                    val agreed = projectNostromoAgreement(api.confirm(conversation, version, hash, p.revision), conversation)
                    if (agreed?.phase == "AGREED" && agreed.hash == hash) {
                        val args = api.controlStep(conversation, "prepare", c.message, version, hash)
                        ref = projectControlPresentation(args, c)
                        plan = agreed
                        if (ref == null) result = "Argumentos no verificables."
                    } else result = "Acuerdo no confirmado."
                } }) { Text("Confirmar objetivo y revisar argumentos") }
            }
            if (p.phase == "AGREED" && ref == null && !attempted) {
                AdaptiveOutlinedButton(enabled = !busy, onClick = { step {
                    ref = projectControlPresentation(api.controlStep(conversation, "prepare", c.message, version, hash), c)
                    if (ref == null) result = "Argumentos no verificables."
                } }) { Text("Revisar argumentos de control") }
            }
            val presentation = ref
            if (presentation != null && !attempted) {
                Text("Argumentos SHA-256 ${c.hash}")
                AdaptiveOutlinedButton(enabled = !busy, onClick = { step {
                    val r = api.controlStep(conversation, "confirm", c.message, version, hash, presentation, c.hash)
                    if ((r["ok"] as? JsonPrimitive)?.booleanOrNull != true ||
                        (r["authority"] as? JsonPrimitive)?.booleanOrNull != false ||
                        (r["phase"] as? JsonPrimitive)?.content != "CONFIRMED" ||
                        (r["presentationRef"] as? JsonPrimitive)?.content != presentation) {
                        result = "Confirmación rechazada."
                    } else {
                        attemptedMessages = attemptedMessages + c.message
                        val outcome = api.controlStep(conversation, "execute", c.message, version, hash)
                        val receipt = (outcome["receiptRef"] as? JsonPrimitive)?.content
                        result = if ((outcome["authority"] as? JsonPrimitive)?.booleanOrNull == false &&
                            (outcome["status"] as? JsonPrimitive)?.content == "VERIFIED" &&
                            receipt != null && Regex("nostromo-receipt:[a-f0-9]{64}").matches(receipt)) receipt
                        else "Resultado incierto. Recupera sin ejecutar."
                    }
                } }) { Text("Confirmar y ejecutar este control") }
            }
            if (p.phase == "AGREED") {
                AdaptiveOutlinedButton(enabled = !busy, onClick = { step {
                    attemptedMessages = attemptedMessages + c.message
                    val r = api.controlStep(conversation, "recover", c.message, version, hash)
                    val receipt = (r["receiptRef"] as? JsonPrimitive)?.content
                    result = if ((r["authority"] as? JsonPrimitive)?.booleanOrNull == false &&
                        (r["status"] as? JsonPrimitive)?.content == "VERIFIED" &&
                        receipt != null && Regex("nostromo-receipt:[a-f0-9]{64}").matches(receipt)) receipt
                    else "Resultado sin verificar."
                } }) { Text("Recuperar sin ejecutar") }
            }
        }
    }
}

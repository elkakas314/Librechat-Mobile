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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okio.ByteString.Companion.encodeUtf8
import org.koin.compose.koinInject
import kotlin.time.Clock
import kotlinx.serialization.json.longOrNull

internal data class R2Arguments(val ref: String, val hash: String, val display: String, val expiresAt: Long)

/** Accept only the fixed directory contract exposed by the server. */
internal fun projectR2Arguments(json: JsonObject, name: String): R2Arguments? {
    fun str(obj: JsonObject, key: String) = (obj[key] as? JsonPrimitive)?.content
    if ((json["ok"] as? JsonPrimitive)?.booleanOrNull != true ||
        (json["authority"] as? JsonPrimitive)?.booleanOrNull != false ||
        str(json, "phase") != "PREVIEWED" || str(json, "toolId") != "nostromo_tarea_iniciar") return null
    val ref = str(json, "presentationRef") ?: return null
    if (!ref.startsWith("nostromo-argument:") ||
        !isNostromoConversationId(ref.removePrefix("nostromo-argument:"))) return null
    val hash = str(json, "argsHash")?.takeIf { Regex("[a-f0-9]{64}").matches(it) } ?: return null
    val args = json["args"] as? JsonObject ?: return null
    if (args.keys != setOf("argv", "cwd", "timeout_s", "max_output")) return null
    val argv = (args["argv"] as? JsonArray)?.map { (it as? JsonPrimitive)?.content } ?: return null
    val cwd = str(args, "cwd") ?: return null
    if (argv != listOf("mkdir", name) || !cwd.startsWith("/") ||
        str(args, "timeout_s") != "10" || str(args, "max_output") != "256") return null
    // The host hashes JSON with lexicographically sorted object keys.
    val canonical = "{" + args.keys.sorted().joinToString(",") { key ->
        "${JsonPrimitive(key)}:${args.getValue(key)}"
    } + "}"
    if (canonical.encodeUtf8().sha256().hex() != hash) return null
    val expiresAt = (json["expiresAtMs"] as? JsonPrimitive)?.longOrNull ?: return null
    if (expiresAt <= Clock.System.now().toEpochMilliseconds()) return null
    return R2Arguments(ref, hash, "${args.getValue("argv")} · $cwd · 10 s · 256 B", expiresAt)
}

internal fun r2DirectoryName(messages: List<Message>, conversation: String): Pair<String, String>? {
    val latest = latestNostromoUserMessage(messages, conversation) ?: return null
    if (!isNostromoConversationId(latest.messageId) || latest.isUserSubmitted == false ||
        !latest.files.isNullOrEmpty() || !latest.attachments.isNullOrEmpty()) return null
    val match = Regex("^crear directorio nostromo ([A-Za-z0-9][A-Za-z0-9_-]{0,63})$", RegexOption.IGNORE_CASE)
        .matchEntire(latest.text) ?: return null
    return latest.messageId to match.groupValues[1]
}

/** Message timestamps are ISO strings from LibreChat. Reject ambiguous latest turns. */
internal fun latestNostromoUserMessage(messages: List<Message>, conversation: String): Message? {
    val candidates = messages.filter { it.conversationId == conversation && it.isCreatedByUser }
    if (candidates.size == 1) return candidates.single()
    if (candidates.any { it.createdAt == null }) return null
    val latest = candidates.maxOfOrNull { it.createdAt!! } ?: return null
    return candidates.filter { it.createdAt == latest }.singleOrNull()
}

/** Explicit steps only. An uncertain execution can only be reconciled. */
@Composable
internal fun NostromoR2View(conversation: String, agreementRevision: Int?, onAgreementChanged: () -> Unit) {
    val api: NostromoObjectivesApi = koinInject()
    val messages: MessagesApi = koinInject()
    val scope = rememberCoroutineScope()
    var generation by remember(conversation) { mutableIntStateOf(0) }
    var source by remember(conversation) { mutableStateOf<Pair<String, String>?>(null) }
    var agreement by remember(conversation) { mutableStateOf<NostromoAgreementViewData?>(null) }
    var args by remember(conversation) { mutableStateOf<R2Arguments?>(null) }
    var confirmed by remember(conversation) { mutableStateOf(false) }
    var busy by remember(conversation) { mutableStateOf(false) }
    var uncertain by remember(conversation) { mutableStateOf(false) }
    var status by remember(conversation) { mutableStateOf<String?>(null) }
    LaunchedEffect(conversation, generation, agreementRevision) {
        args = null
        confirmed = false
        source = null
        agreement = null
        try {
            source = r2DirectoryName(messages.getMessagesOnce(conversation), conversation)
            agreement = projectNostromoAgreement(api.agreement(conversation), conversation)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { status = "Acuerdo no disponible." }
    }
    fun runStep(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = "Lectura no disponible. Comprueba el receipt antes de continuar." }
            finally { busy = false }
        }
    }
    Column {
        Text("Operación R2")
        status?.let { Text(it) }
        val turn = source
        val plan = agreement
        if (turn != null && plan != null && !uncertain &&
            plan.objective != "Crear directorio NOSTROMO ${turn.second}") {
            Text("Solicitud de directorio: ${turn.second}")
            AdaptiveOutlinedButton(enabled = !busy, onClick = { runStep {
                val r = api.previewR2(conversation, turn.first, plan.revision)
                if ((r["ok"] as? JsonPrimitive)?.booleanOrNull == true &&
                    (r["phase"] as? JsonPrimitive)?.content == "PREVIEWED") {
                    agreement = projectNostromoAgreement(api.agreement(conversation), conversation)
                    status = "Revisa el acuerdo antes de confirmarlo."
                    onAgreementChanged()
                } else status = "Vista previa rechazada."
            } }) { Text("Preparar acuerdo R2") }
        }
        if (turn != null && plan != null && plan.sourceMessage == turn.first && plan.risk == "R2" &&
            plan.objective == "Crear directorio NOSTROMO ${turn.second}" && plan.version != null && plan.hash != null) {
            val version = plan.version
            val hash = plan.hash
            val presentation = args
            if (plan.phase == "AGREED" && presentation == null && !uncertain) {
                AdaptiveOutlinedButton(enabled = !busy, onClick = { runStep {
                    val reply = api.r2Step(conversation, "prepare", turn.first, version, hash)
                    args = projectR2Arguments(reply, turn.second)?.takeIf { it.hash == plan.argumentHash }
                    if (args == null) status = "Argumentos no verificables. No se ejecutó nada."
                } }) { Text("Revisar argumentos R2") }
            }
            if (presentation != null) {
                Text(presentation.display)
                Text("SHA-256 ${presentation.hash}")
                if (!confirmed) AdaptiveOutlinedButton(enabled = !busy, onClick = { runStep {
                    if (presentation.expiresAt <= Clock.System.now().toEpochMilliseconds()) {
                        args = null
                        status = "La vista previa caducó. Revisa los argumentos de nuevo."
                        return@runStep
                    }
                    val r = api.r2Step(conversation, "confirm", turn.first, version, hash, presentation.ref, presentation.hash)
                    confirmed = (r["ok"] as? JsonPrimitive)?.booleanOrNull == true &&
                        (r["phase"] as? JsonPrimitive)?.content == "CONFIRMED" &&
                        (r["presentationRef"] as? JsonPrimitive)?.content == presentation.ref &&
                        (r["authority"] as? JsonPrimitive)?.booleanOrNull == false
                    if (!confirmed) status = "Confirmación rechazada."
                } }) { Text("Confirmar estos argumentos") }
                if (confirmed && !uncertain) AdaptiveOutlinedButton(enabled = !busy, onClick = { runStep {
                    if (presentation.expiresAt <= Clock.System.now().toEpochMilliseconds()) {
                        status = "La autorización caducó. Consulta el resultado sin ejecutar."
                        uncertain = true
                        return@runStep
                    }
                    uncertain = true
                    val r = api.r2Step(conversation, "execute", turn.first, version, hash)
                    val outcome = (r["status"] as? JsonPrimitive)?.content
                    val ref = (r["receiptRef"] as? JsonPrimitive)?.content
                    status = if ((r["authority"] as? JsonPrimitive)?.booleanOrNull == false &&
                        outcome == "VERIFIED" && ref != null &&
                        Regex("nostromo-receipt:[a-f0-9]{64}").matches(ref)) "Receipt: $ref"
                    else "Resultado incierto. Consulta el historial o recupera el resultado."
                } }) { Text("Ejecutar R2 autorizado") }
            }
            if (uncertain || plan.phase == "AGREED") AdaptiveOutlinedButton(enabled = !busy, onClick = { runStep {
                uncertain = true
                val r = api.r2Step(conversation, "recover", turn.first, version, hash)
                status = "Recuperación: ${(r["status"] as? JsonPrimitive)?.content ?: "UNKNOWN"} · ${(r["receiptRef"] as? JsonPrimitive)?.content.orEmpty()}"
            } }) { Text("Recuperar sin ejecutar") }
        }
        AdaptiveOutlinedButton(enabled = !busy, onClick = { generation++ }) { Text("Actualizar operación") }
    }
}

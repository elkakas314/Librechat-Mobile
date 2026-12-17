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

internal data class R2Request(val message: String, val directory: String?) {
    val objective: String get() = directory?.let { "Crear directorio NOSTROMO $it" } ?: "Iniciar canario C39 NOSTROMO"
}

/** Accept only the fixed directory or physical-canary contract exposed by the server. */
internal fun projectR2Arguments(json: JsonObject, name: String?): R2Arguments? {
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
    val expectedArgv = if (name == null) listOf("/usr/bin/sleep", "120") else listOf("mkdir", name)
    val expectedTimeout = if (name == null) "120" else "10"
    if (argv != expectedArgv || !cwd.startsWith("/") ||
        (name == null && cwd != "/home/elkakas314/librechat/vx") ||
        str(args, "timeout_s") != expectedTimeout || str(args, "max_output") != "256") return null
    // The host hashes JSON with lexicographically sorted object keys.
    val canonical = "{" + args.keys.sorted().joinToString(",") { key ->
        "${JsonPrimitive(key)}:${args.getValue(key)}"
    } + "}"
    if (canonical.encodeUtf8().sha256().hex() != hash) return null
    val expiresAt = (json["expiresAtMs"] as? JsonPrimitive)?.longOrNull ?: return null
    if (expiresAt <= Clock.System.now().toEpochMilliseconds()) return null
    return R2Arguments(ref, hash, "${args.getValue("argv")} · $cwd · $expectedTimeout s · 256 B", expiresAt)
}

internal fun r2Request(messages: List<Message>, conversation: String): R2Request? {
    val latest = latestNostromoUserMessage(messages, conversation) ?: return null
    if (!isNostromoConversationId(latest.messageId) || latest.isUserSubmitted == false ||
        !latest.files.isNullOrEmpty() || !latest.attachments.isNullOrEmpty()) return null
    if (latest.text == "iniciar canario c39 nostromo") return R2Request(latest.messageId, null)
    val match = Regex("^crear directorio nostromo ([A-Za-z0-9][A-Za-z0-9_-]{0,63})$", RegexOption.IGNORE_CASE)
        .matchEntire(latest.text) ?: return null
    return R2Request(latest.messageId, match.groupValues[1])
}

internal data class R2ExecutionView(val message: String, val approvalRequired: Boolean = false)

internal fun projectR2Execution(json: JsonObject, canary: Boolean): R2ExecutionView {
    fun value(key: String) = (json[key] as? JsonPrimitive)?.content
    if ((json["authority"] as? JsonPrimitive)?.booleanOrNull != false) {
        return R2ExecutionView("Resultado incierto. Recupera sin ejecutar.")
    }
    if (canary && value("status") == "DENIED" && value("reason") == "LOCAL_APPROVAL_REQUIRED" &&
        (json["retrySafe"] as? JsonPrimitive)?.booleanOrNull == false &&
        json.keys == setOf("status", "reason", "authority", "retrySafe")) {
        return R2ExecutionView("Permiso físico pendiente en el Lenovo.", approvalRequired = true)
    }
    val receipt = value("receiptRef")?.takeIf { Regex("nostromo-receipt:[a-f0-9]{64}").matches(it) }
    val task = value("taskRef")?.takeIf(::isNostromoConversationId)
    if (value("status") == "VERIFIED" && receipt != null && (!canary || task != null)) {
        return R2ExecutionView((if (canary) "Tarea $task · " else "") + "Receipt: $receipt")
    }
    return R2ExecutionView("Resultado incierto. Consulta el historial o recupera sin ejecutar.")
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
    var source by remember(conversation) { mutableStateOf<R2Request?>(null) }
    var agreement by remember(conversation) { mutableStateOf<NostromoAgreementViewData?>(null) }
    var args by remember(conversation) { mutableStateOf<R2Arguments?>(null) }
    var confirmed by remember(conversation) { mutableStateOf(false) }
    var busy by remember(conversation) { mutableStateOf(false) }
    var attemptedMessages by remember(conversation) { mutableStateOf(emptySet<String>()) }
    var status by remember(conversation) { mutableStateOf<String?>(null) }
    LaunchedEffect(conversation, generation, agreementRevision) {
        args = null
        confirmed = false
        source = null
        agreement = null
        try {
            source = r2Request(messages.getMessagesOnce(conversation), conversation)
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
        val uncertain = wasAttempted(attemptedMessages, turn?.message)
        val plan = agreement
        if (turn != null && plan != null && !uncertain &&
            plan.objective != turn.objective) {
            Text("Solicitud: ${turn.objective}")
            AdaptiveOutlinedButton(enabled = !busy, onClick = { runStep {
                val r = api.previewR2(conversation, turn.message, plan.revision)
                if ((r["ok"] as? JsonPrimitive)?.booleanOrNull == true &&
                    (r["phase"] as? JsonPrimitive)?.content == "PREVIEWED") {
                    agreement = projectNostromoAgreement(api.agreement(conversation), conversation)
                    status = "Revisa el acuerdo antes de confirmarlo."
                    onAgreementChanged()
                } else status = "Vista previa rechazada."
            } }) { Text("Preparar acuerdo R2") }
        }
        if (turn != null && plan != null && plan.sourceMessage == turn.message && plan.risk == "R2" &&
            plan.objective == turn.objective && plan.version != null && plan.hash != null) {
            val version = plan.version
            val hash = plan.hash
            val presentation = args
            if (plan.phase == "AGREED" && presentation == null && !uncertain) {
                AdaptiveOutlinedButton(enabled = !busy, onClick = { runStep {
                    val reply = api.r2Step(conversation, "prepare", turn.message, version, hash)
                    args = projectR2Arguments(reply, turn.directory)?.takeIf { it.hash == plan.argumentHash }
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
                    val r = api.r2Step(conversation, "confirm", turn.message, version, hash, presentation.ref, presentation.hash)
                    confirmed = (r["ok"] as? JsonPrimitive)?.booleanOrNull == true &&
                        (r["phase"] as? JsonPrimitive)?.content == "CONFIRMED" &&
                        (r["presentationRef"] as? JsonPrimitive)?.content == presentation.ref &&
                        (r["authority"] as? JsonPrimitive)?.booleanOrNull == false
                    if (!confirmed) status = "Confirmación rechazada."
                } }) { Text("Confirmar estos argumentos") }
                if (turn.directory == null && confirmed) {
                    Text("En la terminal física del Lenovo, autoriza una sola vez el plan confirmado.")
                    Text("/home/elkakas314/.nvm/versions/node/v24.21.0/bin/node " +
                        "/home/elkakas314/librechat/nostromo/runtime/e5-metrics-20261121-r1/r2-operator-approval.mjs " +
                        "authorize $conversation")
                }
                if (confirmed && !uncertain) AdaptiveOutlinedButton(enabled = !busy, onClick = { runStep {
                    if (presentation.expiresAt <= Clock.System.now().toEpochMilliseconds()) {
                        status = "La autorización caducó. Consulta el resultado sin ejecutar."
                        attemptedMessages = attemptedMessages + turn.message
                        return@runStep
                    }
                    attemptedMessages = attemptedMessages + turn.message
                    val r = api.r2Step(conversation, "execute", turn.message, version, hash)
                    val result = projectR2Execution(r, turn.directory == null)
                    status = result.message
                    // The server denies this case before the durable dispatch claim.
                    // All other failures remain uncertain and cannot be re-executed.
                    if (result.approvalRequired) attemptedMessages = attemptedMessages - turn.message
                } }) { Text("Ejecutar R2 autorizado") }
            }
            if (uncertain || plan.phase == "AGREED") AdaptiveOutlinedButton(enabled = !busy, onClick = { runStep {
                attemptedMessages = attemptedMessages + turn.message
                val r = api.r2Step(conversation, "recover", turn.message, version, hash)
                status = projectR2Execution(r, turn.directory == null).message
            } }) { Text("Recuperar sin ejecutar") }
        }
        AdaptiveOutlinedButton(enabled = !busy, onClick = { generation++ }) { Text("Actualizar operación") }
    }
}

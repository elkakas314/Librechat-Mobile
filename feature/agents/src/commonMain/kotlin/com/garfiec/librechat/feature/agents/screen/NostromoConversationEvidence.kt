package com.garfiec.librechat.feature.agents.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Card
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.garfiec.librechat.core.common.identity.AccountState
import com.garfiec.librechat.core.common.identity.ActiveAccountProvider
import com.garfiec.librechat.core.network.api.ConversationsApi
import com.garfiec.librechat.core.network.api.NostromoObjectivesApi
import com.garfiec.librechat.core.network.api.isNostromoConversationId
import com.garfiec.librechat.core.ui.components.AdaptiveButton
import com.garfiec.librechat.core.ui.components.AdaptiveOutlinedButton
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.koin.compose.koinInject

internal data class NostromoReceiptView(
    val reference: String, val capability: String, val outcome: String, val settled: Boolean,
)

@Suppress("ReturnCount")
internal fun projectNostromoReceipts(payload: JsonObject, conversationId: String): List<NostromoReceiptView>? {
    fun primitive(key: String) = payload[key] as? JsonPrimitive
    if (primitive("status")?.content != "READ_OK" ||
        primitive("authority")?.booleanOrNull != false ||
        primitive("conversationId")?.content != conversationId
    ) {
        return null
    }
    val items = payload["items"] as? kotlinx.serialization.json.JsonArray ?: return null
    if (items.size > 64) return null
    return items.map { item ->
        val row = item as? JsonObject ?: return null
        fun string(key: String) = (row[key] as? JsonPrimitive)?.content
        val ref = string("receiptRef") ?: return null
        val capability = string("capability") ?: return null
        val outcome = string("outcome") ?: return null
        if (!Regex("nostromo-receipt:[a-f0-9]{64}").matches(ref) ||
            !Regex("nostromo_[a-z0-9_]{1,80}").matches(capability) ||
            outcome !in setOf("VERIFIED", "FAILED", "UNKNOWN_OUTCOME", "EXECUTED_UNVERIFIED")
        ) {
            return null
        }
        NostromoReceiptView(ref, capability, outcome, (row["settled"] as? JsonPrimitive)?.booleanOrNull == true)
    }
}

/** Read-only view over the server's existing conversation and receipt journal. */
@Composable
internal fun NostromoConversationEvidence(onOpenConversation: (String) -> Unit) {
    val accounts: ActiveAccountProvider = koinInject()
    val account by accounts.state.collectAsState()
    val accountId = (account as? AccountState.Resolved)?.id ?: return
    key(accountId) { AccountConversationEvidence(onOpenConversation) }
}

@Composable
private fun AccountConversationEvidence(onOpenConversation: (String) -> Unit) {
    val conversations: ConversationsApi = koinInject()
    val objectives: NostromoObjectivesApi = koinInject()
    var refresh by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<String?>(null) }
    var choices by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var receipts by remember { mutableStateOf<List<NostromoReceiptView>?>(null) }
    var error by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(refresh) {
        if (refresh == 0) return@LaunchedEffect
        selected = null; choices = emptyList(); receipts = null; error = false; loading = true
        try {
            choices = conversations.getConversations(limit = 25).conversations.mapNotNull { c ->
                val id = c.conversationId ?: return@mapNotNull null
                if (!isNostromoConversationId(id)) null else id to (c.title ?: id)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = true
        } finally {
            loading = false
        }
    }
    LaunchedEffect(selected) {
        val id = selected ?: return@LaunchedEffect
        receipts = null; error = false; loading = true
        try {
            receipts = projectNostromoReceipts(objectives.receipts(id), id)
            if (receipts == null) error = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = true
        } finally {
            loading = false
        }
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column {
            Text("Conversaciones y evidencias NOSTROMO")
            AdaptiveOutlinedButton(onClick = { refresh++ }) { Text("Actualizar conversaciones") }
            if (loading) Text("Consultando el servidor…")
            if (error) Text("Lectura no disponible. Comprueba la sesión y la conexión.")
            if (selected == null) {
                choices.forEach { (id, title) ->
                    AdaptiveOutlinedButton(onClick = { selected = id }) { Text(title) }
                }
            }
            selected?.let { id ->
                AdaptiveButton(onClick = { onOpenConversation(id) }) { Text("Abrir el mismo chat") }
                NostromoAgreementView(id)
                receipts?.let { rows ->
                    if (rows.isEmpty()) Text("Sin receipts registrados.")
                    rows.forEach { r ->
                        Text("${r.capability} · ${if (r.settled) r.outcome else "PENDING"}")
                        Text(r.reference)
                    }
                }
            }
        }
    }
}

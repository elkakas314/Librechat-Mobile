package com.garfiec.librechat.feature.agents.screen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NostromoConversationEvidenceTest {
    private val id = "11111111-2222-4333-8444-555555555555"
    private val ref = "nostromo-receipt:" + "a".repeat(64)

    private fun payload(conversation: String = id, authority: Boolean = false, outcome: String = "VERIFIED") =
        Json.parseToJsonElement(
            """{"status":"READ_OK","authority":$authority,"conversationId":"$conversation",
                |"items":[{"receiptRef":"$ref","capability":"nostromo_proceso_controlar",
                |"outcome":"$outcome","settled":true}]}""".trimMargin(),
        ).jsonObject

    @Test
    fun projectsOnlyBoundServerEvidence() {
        assertEquals(
            listOf(NostromoReceiptView(ref, "nostromo_proceso_controlar", "VERIFIED", true)),
            projectNostromoReceipts(payload(), id),
        )
        assertNull(projectNostromoReceipts(payload(conversation = "other"), id))
        assertNull(projectNostromoReceipts(payload(authority = true), id))
        assertNull(projectNostromoReceipts(payload(outcome = "RUNNING"), id))
    }

    @Test
    fun rejectsMalformedResponses() {
        assertNull(projectNostromoReceipts(Json.parseToJsonElement("""{"status":{}}""").jsonObject, id))
    }

    @Test
    fun mergesOlderPagesWithoutDuplicatesOrInvalidIds() {
        val older = "22222222-2222-4333-8444-555555555555"
        assertEquals(
            listOf(id to "Actual", older to older),
            mergeNostromoConversations(
                listOf(id to "Actual"),
                listOf(id to "Duplicado", null to "Sin ID", "invalid" to "Inválido", older to null),
            ),
        )
    }
}

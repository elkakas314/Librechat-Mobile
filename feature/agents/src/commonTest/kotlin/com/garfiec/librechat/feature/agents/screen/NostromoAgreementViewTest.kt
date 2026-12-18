package com.garfiec.librechat.feature.agents.screen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NostromoAgreementViewTest {
    private val conversation = "11111111-2222-4333-8444-555555555555"
    private val hash = "a".repeat(64)
    private fun response(id: String = conversation, authority: Boolean = false, phase: String = "PREVIEWED") =
        Json.parseToJsonElement(
            """{"ok":true,"authority":$authority,"revision":2,"phase":"$phase",
                |"plan":{"schema":"nostromo.objective.handoff.v1","conversation_ref":"$id",
                |"plan_version":1,"plan_hash":"$hash","objective":"Consultar estado",
                |"expected_result":"Lectura verificable","risk":"R0",
                |"acceptance_criteria":[{"criterion_id":"read","predicate_ref":"nostromo.status.read"}],
                |"capability_refs":["nostromo_estado"]}}""".trimMargin(),
        ).jsonObject

    @Test
    fun acceptsOnlyBoundReadOnlyPlans() {
        assertEquals(hash, projectNostromoAgreement(response(), conversation)?.hash)
        assertEquals(listOf("read · nostromo.status.read"), projectNostromoAgreement(response(), conversation)?.criteria)
        assertEquals(listOf("nostromo_estado"), projectNostromoAgreement(response(), conversation)?.capabilities)
        assertNull(projectNostromoAgreement(response(id = "other"), conversation))
        assertNull(projectNostromoAgreement(response(authority = true), conversation))
        assertNull(projectNostromoAgreement(response(phase = "DISPATCHING"), conversation))
    }

    @Test
    fun acceptsEmptyJournal() {
        val empty = Json.parseToJsonElement(
            """{"ok":true,"authority":false,"revision":0,"phase":"NONE"}""",
        ).jsonObject
        assertEquals("NONE", projectNostromoAgreement(empty, conversation)?.phase)
    }
}

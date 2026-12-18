package com.garfiec.librechat.feature.agents.screen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NostromoProcessControlViewTest {
    private val job = "11111111-2222-4333-8444-555555555555"
    private val control = ProcessControl("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", "pause", job)
    private fun response(action: String = "pause") = Json.parseToJsonElement(
        """{"ok":true,"authority":false,"phase":"PREVIEWED","toolId":"nostromo_proceso_controlar",
           |"expiresAtMs":9999999999999,"presentationRef":"nostromo-argument:$job","argsHash":"${control.hash}",
           |"args":{"action":"$action","jobId":"$job"}}""".trimMargin()
    ).jsonObject

    @Test
    fun rejectsChangedControlArguments() {
        assertEquals("nostromo-argument:$job", projectControlPresentation(response(), control))
        assertNull(projectControlPresentation(response("resume"), control))
    }
}

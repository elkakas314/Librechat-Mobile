package com.garfiec.librechat.feature.agents.screen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NostromoAgentReadViewTest {
    private val id = "11111111-2222-4333-8444-555555555555"
    private val spec = AgentReadSpec("status", "objective", "nostromo_estado", "{}")
    private fun response(tool: String = "nostromo_estado", args: String = "{}") = Json.parseToJsonElement(
        """{"ok":true,"authority":false,"phase":"PREVIEWED","toolId":"$tool","args":$args,
           |"argsHash":"${spec.hash}","expiresAtMs":9999999999999,"presentationRef":"nostromo-argument:$id"}""".trimMargin()
    ).jsonObject

    @Test
    fun acceptsOnlyFixedArguments() {
        assertEquals("nostromo-argument:$id", agentReadPresentation(response(), spec))
        assertNull(agentReadPresentation(response("nostromo_metricas"), spec))
        assertNull(agentReadPresentation(response(args = """{"cwd":"/"}"""), spec))
    }
}

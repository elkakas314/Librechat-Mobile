package com.garfiec.librechat.feature.agents.screen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okio.ByteString.Companion.encodeUtf8
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NostromoStatusAgentViewTest {
    private val id = "11111111-2222-4333-8444-555555555555"
    private val hash = "{}".encodeUtf8().sha256().hex()
    private fun response(tool: String = "nostromo_estado", args: String = "{}") = Json.parseToJsonElement(
        """{"ok":true,"authority":false,"phase":"PREVIEWED","toolId":"$tool","args":$args,
           |"argsHash":"$hash","expiresAtMs":9999999999999,"presentationRef":"nostromo-argument:$id"}""".trimMargin()
    ).jsonObject

    @Test
    fun acceptsOnlyFixedStatusArguments() {
        assertEquals("nostromo-argument:$id", statusPresentation(response()))
        assertNull(statusPresentation(response("nostromo_metricas")))
        assertNull(statusPresentation(response(args = """{"cwd":"/"}""")))
    }
}

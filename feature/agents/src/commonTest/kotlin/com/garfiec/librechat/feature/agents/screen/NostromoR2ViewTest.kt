package com.garfiec.librechat.feature.agents.screen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okio.ByteString.Companion.encodeUtf8
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NostromoR2ViewTest {
    private val canonical = """{"argv":["mkdir","demo"],"cwd":"/tmp/nostromo","max_output":256,"timeout_s":10}"""
    private val hash = canonical.encodeUtf8().sha256().hex()
    private fun response(digest: String = hash, authority: Boolean = false) = Json.parseToJsonElement(
        """{"ok":true,"authority":$authority,"phase":"PREVIEWED","toolId":"nostromo_tarea_iniciar",
            |"expiresAtMs":9999999999999,"presentationRef":"nostromo-argument:11111111-2222-4333-8444-555555555555",
            |"argsHash":"$digest","args":{"argv":["mkdir","demo"],"cwd":"/tmp/nostromo",
            |"timeout_s":10,"max_output":256}}""".trimMargin(),
    ).jsonObject

    @Test
    fun verifiesExactPresentedArguments() {
        assertEquals(hash, projectR2Arguments(response(), "demo")?.hash)
        assertNull(projectR2Arguments(response(), "other"))
        assertNull(projectR2Arguments(response(digest = "a".repeat(64)), "demo"))
        assertNull(projectR2Arguments(response(authority = true), "demo"))
    }
}

package com.garfiec.librechat.feature.agents.screen

import com.garfiec.librechat.core.model.Message
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okio.ByteString.Companion.encodeUtf8
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse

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

    @Test
    fun acceptsOnlyExactCanaryRequestAndArguments() {
        val cwd = "/home/elkakas314/librechat/vx"
        val args = """{"argv":["/usr/bin/sleep","120"],"cwd":"$cwd","max_output":256,"timeout_s":120}"""
        val digest = args.encodeUtf8().sha256().hex()
        fun canary(body: String = args, hash: String = digest) = Json.parseToJsonElement(
            """{"ok":true,"authority":false,"phase":"PREVIEWED","toolId":"nostromo_tarea_iniciar",
                |"expiresAtMs":9999999999999,"presentationRef":"nostromo-argument:11111111-2222-4333-8444-555555555555",
                |"argsHash":"$hash","args":$body}""".trimMargin(),
        ).jsonObject
        assertEquals(digest, projectR2Arguments(canary(), null)?.hash)
        assertNull(projectR2Arguments(canary(), "demo"))
        assertNull(projectR2Arguments(canary(args.replace(cwd, "/tmp")), null))
        assertNull(projectR2Arguments(canary(args.replace("120", "121")), null))
        assertNull(projectR2Arguments(canary(hash = "a".repeat(64)), null))
        fun message(text: String, submitted: Boolean = true) = Message(
            messageId = "11111111-2222-4333-8444-555555555555", conversationId = "conversation",
            isCreatedByUser = true, isUserSubmitted = submitted, text = text,
        )
        assertEquals(null, r2Request(listOf(message("iniciar canario c39 nostromo", false)), "conversation"))
        assertEquals(null, r2Request(listOf(message("iniciar canario c39 nostromo extra")), "conversation"))
        assertEquals("Iniciar canario C39 NOSTROMO",
            r2Request(listOf(message("iniciar canario c39 nostromo")), "conversation")?.objective)
    }


    @Test
    fun uncertainControlLocksOnlyItsOwnTurn() {
        val attempted = setOf("pause-message")
        assertTrue(wasAttempted(attempted, "pause-message"))
        assertFalse(wasAttempted(attempted, "resume-message"))
        assertFalse(wasAttempted(attempted, null))
        assertTrue(wasAttempted(attempted + "resume-message", "pause-message"))
    }

    @Test
    fun onlyPreDispatchCanaryDenialAllowsPhysicalApproval() {
        fun response(status: String, reason: String, authority: Boolean = false) =
            Json.parseToJsonElement("""{"status":"$status","reason":"$reason","authority":$authority,"retrySafe":false}""").jsonObject
        val denied = response("DENIED", "LOCAL_APPROVAL_REQUIRED")
        assertTrue(projectR2Execution(denied, true).approvalRequired)
        assertFalse(projectR2Execution(denied, false).approvalRequired)
        assertFalse(projectR2Execution(response("UNKNOWN_OUTCOME", "LOCAL_APPROVAL_REQUIRED"), true).approvalRequired)
        assertFalse(projectR2Execution(response("DENIED", "LOCAL_APPROVAL_REQUIRED", true), true).approvalRequired)
        val receipt = "nostromo-receipt:" + "a".repeat(64)
        val task = "11111111-2222-4333-8444-555555555555"
        val verified = Json.parseToJsonElement(
            """{"status":"VERIFIED","authority":false,"receiptRef":"$receipt","taskRef":"$task"}""",
        ).jsonObject
        assertTrue(projectR2Execution(verified, true).message.contains(task))
        assertTrue(projectR2Execution(verified, true).message.contains(receipt))
    }

}

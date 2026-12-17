package com.garfiec.librechat.core.network.api

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.http.path
import com.garfiec.librechat.core.common.result.ApiException
import com.garfiec.librechat.core.network.client.ServerUrlProvider
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Uses the existing account-scoped LibreChat client and its switch barrier. */
class NostromoObjectivesApi(private val client: HttpClient, private val server: ServerUrlProvider) {
    suspend fun hostResources(): JsonObject = readProjection(listOf("siwc", "resources", "readback"))

    suspend fun providerLifecycle(): JsonObject = readProjection(listOf("siwc", "lifecycle"))

    private suspend fun readProjection(route: List<String>): JsonObject {
        val response = client.get {
            url { path(*(listOf("api", "nostromo") + route).toTypedArray()) }
        }
        check(response.status.isSuccess()) { "NOSTROMO_READBACK_UNAVAILABLE" }
        return response.body()
    }

    suspend fun agreement(conversationId: String): JsonObject {
        require(isNostromoConversationId(conversationId))
        val response = client.get {
            url { path("api", "nostromo", "objectives", conversationId) }
        }
        check(response.status.isSuccess()) { "NOSTROMO_AGREEMENT_UNAVAILABLE" }
        return response.body()
    }

    suspend fun execution(conversationId: String, version: Int, hash: String): JsonObject {
        require(isNostromoConversationId(conversationId) && version > 0 && Regex("[a-f0-9]{64}").matches(hash))
        val response = client.get {
            url { path("api", "nostromo", "objectives", conversationId, "execution") }
            parameter("plan_version", version)
            parameter("plan_hash", hash)
        }
        check(response.status.isSuccess()) { "NOSTROMO_EXECUTION_READ_UNAVAILABLE" }
        return response.body()
    }

    private suspend fun postBound(conversationId: String, route: List<String>, body: JsonObject): JsonObject {
        require(isNostromoConversationId(conversationId))
        val base = Url(server.awaitBaseUrl())
        require(base.protocol.name == "https" ||
            (base.protocol.name == "http" && base.host in setOf("localhost", "127.0.0.1")))
        val host = if (':' in base.host) "[${base.host}]" else base.host
        val port = if (base.port == base.protocol.defaultPort) "" else ":${base.port}"
        val response = client.post {
            url { path(*(listOf("api", "nostromo", "objectives", conversationId) + route).toTypedArray()) }
            header(HttpHeaders.Origin, "${base.protocol.name}://$host$port")
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        check(response.status.isSuccess()) { "NOSTROMO_REQUEST_UNAVAILABLE" }
        return response.body()
    }

    /** Confirms only the displayed plan. Execution and R2 grants remain separate. */
    suspend fun confirm(conversationId: String, version: Int, hash: String, revision: Int): JsonObject {
        require(isNostromoConversationId(conversationId) && version > 0 && revision >= 0)
        require(Regex("[a-f0-9]{64}").matches(hash))
        return postBound(conversationId, listOf("confirm"), buildJsonObject {
                put("plan_version", version)
                put("plan_hash", hash)
                put("revision", revision)
        })
    }

    suspend fun previewR2(conversationId: String, message: String, revision: Int): JsonObject {
        require(isNostromoConversationId(message) && revision >= 0)
        return postBound(conversationId, listOf("r2", "preview"), buildJsonObject {
            put("source_user_message_id", message)
            put("revision", revision)
        })
    }

    suspend fun r2Step(
        conversationId: String, step: String, message: String, version: Int, hash: String,
        presentation: String? = null, argsHash: String? = null,
    ): JsonObject {
        require(step in setOf("prepare", "confirm", "execute", "recover"))
        require(isNostromoConversationId(message) && version > 0 && Regex("[a-f0-9]{64}").matches(hash))
        if (step == "confirm") {
            require(presentation?.startsWith("nostromo-argument:") == true &&
                isNostromoConversationId(presentation.removePrefix("nostromo-argument:")) &&
                argsHash != null && Regex("[a-f0-9]{64}").matches(argsHash))
        }
        val body = buildJsonObject {
            put("source_user_message_id", message)
            put("plan_version", version)
            put("plan_hash", hash)
            if (step == "confirm") {
                put("presentation_ref", requireNotNull(presentation))
                put("args_hash", requireNotNull(argsHash))
            }
        }
        return try {
            postBound(conversationId, listOf("r2", step), body)
        } catch (e: ApiException) {
            // The server returns 403 before claiming the exact physical canary.
            // Other denials remain errors and must never enable another dispatch.
            if (step != "execute") throw e
            projectPhysicalApprovalDenial(e.statusCode, e.body) ?: throw e
        }
    }

    suspend fun externalPreview(conversationId: String, message: String, revision: Int): JsonObject {
        require(isNostromoConversationId(message) && revision >= 0)
        return postBound(conversationId, listOf("external-preview"), buildJsonObject {
            put("source_user_message_id", message)
            put("revision", revision)
        })
    }

    /** Fixed read-agent route. The host resolves the owned turn and tool. */
    suspend fun agentReadStep(
        conversationId: String, step: String, message: String, version: Int, hash: String,
        presentation: String? = null, argsHash: String? = null,
    ): JsonObject {
        require(step in setOf("prepare", "confirm", "execute"))
        require(isNostromoConversationId(message) && version > 0 && Regex("[a-f0-9]{64}").matches(hash))
        val route = if (step == "execute") listOf("execute-turn") else listOf("arguments", step)
        return postBound(conversationId, route, buildJsonObject {
            put("source_user_message_id", message)
            put("plan_version", version)
            put("plan_hash", hash)
            if (step == "confirm") {
                val ref = requireNotNull(presentation)
                require(ref.startsWith("nostromo-argument:") &&
                    isNostromoConversationId(ref.removePrefix("nostromo-argument:")) &&
                    argsHash != null && Regex("[a-f0-9]{64}").matches(argsHash))
                put("presentation_ref", ref)
                put("args_hash", requireNotNull(argsHash))
            }
            if (step == "execute") put("execution_mode", "agent")
        })
    }

    suspend fun controlPreview(conversationId: String, message: String, revision: Int): JsonObject {
        require(isNostromoConversationId(message) && revision >= 0)
        return postBound(conversationId, listOf("c39", "preview"), buildJsonObject {
            put("source_user_message_id", message)
            put("revision", revision)
        })
    }

    suspend fun controlStep(
        conversationId: String, step: String, message: String, version: Int, hash: String,
        presentation: String? = null, argsHash: String? = null,
    ): JsonObject {
        require(step in setOf("prepare", "confirm", "execute", "recover"))
        require(isNostromoConversationId(message) && version > 0 && Regex("[a-f0-9]{64}").matches(hash))
        if (step == "confirm") {
            val ref = requireNotNull(presentation)
            require(ref.startsWith("nostromo-argument:") &&
                isNostromoConversationId(ref.removePrefix("nostromo-argument:")) &&
                argsHash != null && Regex("[a-f0-9]{64}").matches(argsHash))
        }
        return postBound(conversationId, listOf("c39", step), buildJsonObject {
            put("source_user_message_id", message)
            put("plan_version", version)
            put("plan_hash", hash)
            if (step == "confirm") {
                put("presentation_ref", requireNotNull(presentation))
                put("args_hash", requireNotNull(argsHash))
            }
        })
    }

    suspend fun receipts(conversationId: String): JsonObject {
        require(isNostromoConversationId(conversationId))
        val response = client.get {
            url { path("api", "nostromo", "objectives", conversationId, "receipts") }
        }
        check(response.status.isSuccess()) { "NOSTROMO_RECEIPTS_UNAVAILABLE" }
        return response.body()
    }
}

fun isNostromoConversationId(value: String): Boolean =
    value.length == 36 && value.withIndex().all { (i, c) ->
        if (i in listOf(8, 13, 18, 23)) {
            c == '-'
        } else {
            c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
        }
    }

/** Recognize only the server's pre-dispatch physical-approval denial. */
internal fun projectPhysicalApprovalDenial(status: Int, body: String?): JsonObject? {
    if (status != 403 || body == null || body.length > 2048) return null
    val json = try { Json.parseToJsonElement(body) as? JsonObject } catch (_: Exception) { null } ?: return null
    fun value(key: String) = (json[key] as? JsonPrimitive)?.content
    if (value("status") != "DENIED" || value("reason") != "LOCAL_APPROVAL_REQUIRED" ||
        (json["authority"] as? JsonPrimitive)?.let { it.isString || it.booleanOrNull != false } != false ||
        (json["retrySafe"] as? JsonPrimitive)?.let { it.isString || it.booleanOrNull != false } != false ||
        json.keys != setOf("status", "reason", "authority", "retrySafe")) return null
    return json
}

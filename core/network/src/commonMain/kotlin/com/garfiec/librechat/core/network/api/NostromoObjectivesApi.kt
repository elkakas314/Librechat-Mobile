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
import com.garfiec.librechat.core.network.client.ServerUrlProvider
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonObject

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
        return postBound(conversationId, listOf("r2", step), buildJsonObject {
            put("source_user_message_id", message)
            put("plan_version", version)
            put("plan_hash", hash)
            if (step == "confirm") {
                put("presentation_ref", requireNotNull(presentation))
                put("args_hash", requireNotNull(argsHash))
            }
        })
    }

    suspend fun externalPreview(conversationId: String, message: String, revision: Int): JsonObject {
        require(isNostromoConversationId(message) && revision >= 0)
        return postBound(conversationId, listOf("external-preview"), buildJsonObject {
            put("source_user_message_id", message)
            put("revision", revision)
        })
    }

    /** Fixed status-agent route. The host resolves the owned turn and tool. */
    suspend fun statusAgentStep(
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

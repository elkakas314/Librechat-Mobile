package com.garfiec.librechat.core.network.api

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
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
    suspend fun agreement(conversationId: String): JsonObject {
        require(isNostromoConversationId(conversationId))
        val response = client.get {
            url { path("api", "nostromo", "objectives", conversationId) }
        }
        check(response.status.isSuccess()) { "NOSTROMO_AGREEMENT_UNAVAILABLE" }
        return response.body()
    }

    /** Confirms only the displayed plan. Execution and R2 grants remain separate. */
    suspend fun confirm(conversationId: String, version: Int, hash: String, revision: Int): JsonObject {
        require(isNostromoConversationId(conversationId) && version > 0 && revision >= 0)
        require(Regex("[a-f0-9]{64}").matches(hash))
        val base = Url(server.awaitBaseUrl())
        require(base.protocol.name == "https" ||
            (base.protocol.name == "http" && base.host in setOf("localhost", "127.0.0.1")))
        val host = if (':' in base.host) "[${base.host}]" else base.host
        val port = if (base.port == base.protocol.defaultPort) "" else ":${base.port}"
        val origin = "${base.protocol.name}://$host$port"
        val response = client.post {
            url { path("api", "nostromo", "objectives", conversationId, "confirm") }
            header(HttpHeaders.Origin, origin)
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject {
                put("plan_version", version)
                put("plan_hash", hash)
                put("revision", revision)
            })
        }
        check(response.status.isSuccess()) { "NOSTROMO_CONFIRMATION_UNAVAILABLE" }
        return response.body()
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

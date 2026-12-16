package com.garfiec.librechat.core.network.api

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.http.isSuccess
import io.ktor.http.path
import kotlinx.serialization.json.JsonObject

/** Uses the existing account-scoped LibreChat client and its switch barrier. */
class NostromoObjectivesApi(private val client: HttpClient) {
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

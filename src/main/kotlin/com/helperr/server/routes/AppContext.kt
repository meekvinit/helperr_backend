package com.helperr.server.routes

import com.helperr.server.*
import com.helperr.server.db.Mappers
import com.helperr.server.db.Store
import com.helperr.server.realtime.SocketIoHub
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.utils.io.*
import kotlinx.io.readByteArray
import kotlinx.serialization.json.*
import org.bson.Document

class AppContext(
    val config: Config,
    val store: Store,
    val mappers: Mappers,
    val hub: SocketIoHub,
    val auth: AuthService,
) {
    fun userJson(d: Document?): JsonObject? = mappers.user(d)
    fun publicUserJson(d: Document?): JsonObject? = mappers.publicUser(mappers.user(d))
    fun posterSummary(d: Document?): JsonObject? = mappers.posterSummary(mappers.user(d))

    /** Full card data for listing other users, minus private account fields. */
    fun helperJson(d: Document?): JsonObject? = mappers.user(d)?.let { u -> JsonObject(u - PRIVATE_FIELDS) }

    /** Pushes a just-created message to both participants so open clients update instantly. */
    suspend fun broadcastMessage(conv: Document, message: JsonObject) {
        val participants = conv.strList("participants")
        val users = store.getUsersByIds(participants)
        val convJson = mappers.conversation(conv) ?: return
        for (participantId in participants) {
            val otherId = participants.firstOrNull { it != participantId }
            hub.emitToUser(participantId, "message:new", buildJsonObject {
                put("message", message)
                put("conversation", convJson.plus(
                    "lastMessage" to (message["content"] ?: JsonNull),
                    "lastMessageAt" to (message["timestamp"] ?: JsonNull),
                    "lastSenderId" to (message["senderId"] ?: JsonNull),
                    "otherUser" to (publicUserJson(otherId?.let { users[it] }) ?: JsonNull),
                ))
            })
        }
    }

    /** Creates a message, bumps the conversation preview, and broadcasts it. */
    suspend fun postMessage(
        conv: Document, senderId: String, receiverId: String?, content: String, type: String,
        attachment: Any? = null, bidId: String? = null, extra: Map<String, JsonElement> = emptyMap(),
        updatePreview: Boolean = true,
    ): JsonObject {
        val msg = store.createMessage(conv.id(), senderId, receiverId, content, type, attachment, bidId)
        if (updatePreview) store.updateLastMessage(conv.id(), content, msg.date("timestamp")!!, senderId)
        val json = mappers.message(msg)!!
        broadcastMessage(conv, if (extra.isEmpty()) json else JsonObject(json + extra))
        return json
    }

    companion object {
        const val MAX_JSON_BYTES = 8L * 1024 * 1024
        val PRIVATE_FIELDS = setOf("email", "googleId", "authProvider", "escrowBalance", "savedHelperIds")
    }
}

/** Reads the JSON request body (Express semantics: missing body → {}), bounded to 8 MB. */
suspend fun ApplicationCall.jsonBody(): JsonObject {
    val declared = request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    if (declared != null && declared > AppContext.MAX_JSON_BYTES) fail(HttpStatusCode.PayloadTooLarge, "Request body too large")
    val bytes = receiveChannel().readRemaining(AppContext.MAX_JSON_BYTES + 1).readByteArray()
    if (bytes.size > AppContext.MAX_JSON_BYTES) fail(HttpStatusCode.PayloadTooLarge, "Request body too large")
    if (bytes.isEmpty()) return JsonObject(emptyMap())
    val parsed = try {
        AppJson.parseToJsonElement(bytes.decodeToString())
    } catch (_: Exception) {
        badRequest("Invalid JSON body")
    }
    return parsed as? JsonObject ?: badRequest("Invalid JSON body")
}

fun ApplicationCall.pathParam(name: String): String = parameters[name] ?: notFound("Not found")

/** JS `parseInt(x, 10)` for a JSON value: leading integer digits, else null. */
fun JsonElement?.parseIntJs(): Int? {
    val p = this as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    p.doubleOrNull?.let { if (!p.isString) return if (it.isFinite()) it.toLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt() else null }
    val m = Regex("^\\s*([+-]?\\d+)").find(p.content) ?: return null
    return m.groupValues[1].toLongOrNull()?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt()
}

/** JS `Number(x)` for a JSON value (null when NaN/missing). */
fun JsonElement?.toNumberJs(): Double? {
    val p = this as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    p.booleanOrNull?.let { if (!p.isString) return if (it) 1.0 else 0.0 }
    val s = p.content.trim()
    if (s.isEmpty()) return 0.0
    return s.toDoubleOrNull()?.takeIf { !it.isNaN() }
}

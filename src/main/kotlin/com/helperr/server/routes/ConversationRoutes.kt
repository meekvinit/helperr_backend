package com.helperr.server.routes

import com.helperr.server.*
import io.ktor.http.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.json.*
import org.bson.Document

private val MESSAGE_TYPES = setOf("text", "image", "video", "file", "audio", "location")
private const val MAX_MESSAGE_CHARS = 10_000

fun Route.conversationRoutes(ctx: AppContext) = with(ctx) {

    post("/api/conversations") {
        val uid = call.requireUserId()
        val body = call.jsonBody()
        val participantId = body.str("participantId")?.takeIf { it.isNotEmpty() } ?: badRequest("participantId is required")
        if (participantId == uid) badRequest("You can't start a conversation with yourself")
        val other = store.getUser(participantId) ?: notFound("User not found")

        var conv = store.findConversationBetween(uid, participantId)
        var taskPosterId: String? = null
        if (conv == null) {
            val task = body.str("taskId")?.takeIf { it.isNotEmpty() }?.let { store.getTask(it) }
            taskPosterId = task?.str("posterId")
            conv = store.findOrCreateConversation(uid, participantId, task?.id(), task?.str("title"))
        } else {
            conv.str("taskId")?.let { taskPosterId = store.getTask(it)?.str("posterId") }
        }
        call.respond(HttpStatusCode.Created, JsonObject(mappers.conversation(conv)!! + mapOf(
            "taskPosterId" to JsonPrimitive(taskPosterId),
            "otherUser" to (publicUserJson(other) ?: JsonNull),
        )))
    }

    get("/api/conversations") {
        val uid = call.requireUserId()
        val convs = store.conversationsForUser(uid)
        val otherIds = convs.map { c -> c.strList("participants").firstOrNull { it != uid } }
        val others = store.getUsersByIds(otherIds)
        val taskPosters = store.getTasksByIds(convs.mapNotNull { it.str("taskId") }.distinct())
        call.respond(JsonArray(convs.mapIndexed { i, c ->
            JsonObject(mappers.conversation(c)!! + mapOf(
                "taskPosterId" to JsonPrimitive(c.str("taskId")?.let { taskPosters[it]?.str("posterId") }),
                "otherUser" to (publicUserJson(otherIds[i]?.let { others[it] }) ?: JsonNull),
            ))
        }))
    }

    suspend fun io.ktor.server.application.ApplicationCall.participantConversation(uid: String): Document {
        val conv = store.getConversation(pathParam("id")) ?: notFound("Conversation not found")
        if (uid !in conv.strList("participants")) forbidden("Forbidden")
        return conv
    }

    get("/api/conversations/{id}/messages") {
        val uid = call.requireUserId()
        val conv = call.participantConversation(uid)
        val messages = store.messagesForConversation(conv.id())
        val bids = store.getBidsByIds(messages.mapNotNull { it.str("bidId") }.distinct())
        call.respond(JsonArray(messages.map { m ->
            val json = mappers.message(m)!!
            val bidId = m.str("bidId")
            if (bidId != null) JsonObject(json + ("bidStatus" to JsonPrimitive(bids[bidId]?.str("status")))) else json
        }))
    }

    post("/api/conversations/{id}/messages") {
        val uid = call.requireUserId()
        val conv = call.participantConversation(uid)
        val body = call.jsonBody()
        if (!body["content"].truthy()) badRequest("content is required")
        val content = body.str("content")!!
        if (content.length > MAX_MESSAGE_CHARS) badRequest("content must be at most $MAX_MESSAGE_CHARS characters")
        // Clients may only send user-level message types; system/offer/completion messages are server-generated.
        val type = body.str("type")?.takeIf { it.isNotEmpty() } ?: "text"
        if (type !in MESSAGE_TYPES) badRequest("Invalid message type")
        val attachment = body["attachment"]?.takeIf { it !is JsonNull }?.let {
            if (it !is JsonObject) badRequest("attachment must be an object")
            if (it.toString().length > 4096) badRequest("attachment is too large")
            it.toBson()
        }
        val receiverId = conv.strList("participants").firstOrNull { it != uid }
        val message = postMessage(conv, uid, receiverId, content, type, attachment)
        call.respond(HttpStatusCode.Created, message)
    }
}

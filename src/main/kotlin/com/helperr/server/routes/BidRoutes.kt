package com.helperr.server.routes

import com.helperr.server.*
import com.helperr.server.db.isDuplicateKey
import com.helperr.server.domain.TaskDerivations
import com.mongodb.client.model.Updates
import io.ktor.http.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.json.*
import org.bson.Document
import java.util.Date

private val BID_STATUSES = setOf("pending", "accepted", "rejected", "withdrawn")

fun Route.bidRoutes(ctx: AppContext) = with(ctx) {

    get("/api/tasks/{taskId}/bids") {
        val bids = store.bidsForTask(call.pathParam("taskId"))
        val helpers = store.getUsersByIds(bids.map { it.str("helperId") })
        call.respond(JsonArray(bids.map { b ->
            JsonObject(mappers.bid(b)!! + ("helper" to (publicUserJson(helpers[b.str("helperId")]) ?: JsonNull)))
        }))
    }

    post("/api/tasks/{taskId}/bids") {
        val uid = call.requireUserId()
        val taskId = call.pathParam("taskId")
        val body = call.jsonBody()
        val task = store.getTask(taskId) ?: notFound("Task not found")
        if (task.str("posterId") == uid) badRequest("You can't send an offer on your own task")
        val spotsTotal = task.int("spotsTotal") ?: 0
        if (spotsTotal != 0) {
            val accepted = store.acceptedBidCounts(listOf(taskId))[taskId] ?: 0
            if (accepted >= spotsTotal) badRequest("This task is fully booked")
        }
        if (store.bidByTaskAndHelper(taskId, uid) != null) badRequest("You've already sent an offer for this task")

        val proposedRate = body["proposedRate"].toNumberJs()
        if (proposedRate != null && (proposedRate < 0 || proposedRate > 10_000_000)) badRequest("proposedRate must be between 0 and 10000000")
        val rateType = body.str("rateType")?.takeIf { it.isNotEmpty() } ?: "hourly"
        if (rateType !in setOf("hourly", "fixed")) badRequest("Invalid rateType")
        val note = body.str("message") ?: ""
        if (note.length > 2000) badRequest("message must be at most 2000 characters")

        val bid = Document("_id", newId())
            .append("taskId", taskId)
            .append("helperId", uid)
            .append("proposedRate", proposedRate)
            .append("rateType", rateType)
            .append("message", note)
            .append("status", "pending")
            .append("createdAt", Date())
        try {
            store.insertBid(bid)
        } catch (e: Throwable) {
            if (e.isDuplicateKey()) badRequest("You've already sent an offer for this task")
            throw e
        }
        store.incApplicantCount(taskId, 1)

        val posterId = task.str("posterId")!!
        val conv = store.findOrCreateConversation(uid, posterId, taskId, task.str("title"))
        val content = TaskDerivations.offerMessage(
            rateType, proposedRate, task.int("spotsTotal"), task.dbl("estimatedHours"),
            task.str("title") ?: "", task.str("description"), note,
        )
        postMessage(conv, uid, posterId, content, "offer", bidId = bid.id(), extra = mapOf("bidStatus" to JsonPrimitive("pending")))

        call.respond(HttpStatusCode.Created, JsonObject(mappers.bid(bid)!! + ("conversationId" to JsonPrimitive(conv.id()))))
    }

    patch("/api/bids/{id}") {
        val uid = call.requireUserId()
        val id = call.pathParam("id")
        val body = call.jsonBody()
        val bid = store.getBid(id) ?: notFound("Bid not found")
        val task = store.getTask(bid.str("taskId"))
        if (task != null && task.str("posterId") != uid) forbidden("Only the task poster can update this bid")
        // Orphaned bids (task deleted) can only be touched by nobody meaningful; block them too.
        if (task == null) forbidden("Only the task poster can update this bid")

        val newStatus = body.str("status")?.takeIf { it.isNotEmpty() } ?: bid.str("status")!!
        if (newStatus !in BID_STATUSES) badRequest("Invalid status")
        val oldStatus = bid.str("status")
        val hasSpots = (task.int("spotsTotal") ?: 0) != 0

        if (newStatus == "accepted" && oldStatus != "accepted" && hasSpots) {
            if (!store.reserveSpot(task.id())) badRequest("All spots for this task are already filled")
        }
        val updated = if (newStatus == oldStatus) bid else store.setBidStatus(id, newStatus) ?: notFound("Bid not found")
        if (oldStatus == "accepted" && newStatus != "accepted" && hasSpots) store.releaseSpot(task.id())

        val helperId = updated.str("helperId")!!
        if (newStatus == "accepted") store.updateTask(task.id(), Updates.set("assignedHelperId", helperId))

        if (newStatus == "accepted" || newStatus == "rejected") {
            store.findConversationBetween(uid, helperId)?.let { conv ->
                val content = if (newStatus == "accepted") "Accepted your offer for \"${task.str("title")}\". Let's get it done!"
                else "Declined your offer for \"${task.str("title")}\"."
                postMessage(conv, uid, helperId, content, "text")
            }
            hub.emitToUser(helperId, "bid:updated", buildJsonObject {
                put("bidId", updated.id()); put("taskId", updated.str("taskId")); put("status", newStatus)
            })
        }
        call.respond(mappers.bid(updated)!!)
    }

    delete("/api/bids/{id}") {
        val uid = call.requireUserId()
        val id = call.pathParam("id")
        val bid = store.getBid(id) ?: notFound("Bid not found")
        if (bid.str("helperId") != uid) forbidden("Only the offer sender can withdraw this offer")
        if (bid.str("status") != "pending") badRequest("Only pending offers can be withdrawn")
        if (!store.deletePendingBid(id)) badRequest("Only pending offers can be withdrawn")

        val task = store.getTask(bid.str("taskId"))
        if (task != null) {
            store.incApplicantCount(task.id(), -1)
            val posterId = task.str("posterId")!!
            store.findConversationBetween(uid, posterId)?.let { conv ->
                val helperName = store.getUser(uid)?.str("name")?.split(" ")?.firstOrNull() ?: "The helper"
                postMessage(conv, uid, posterId, "$helperName has unsent their offer for \"${task.str("title")}\".", "system")
            }
        }
        call.respond(buildJsonObject { put("success", true) })
    }
}

package com.helperr.server.routes

import com.helperr.server.*
import com.helperr.server.domain.Geo
import com.helperr.server.domain.LatLng
import com.helperr.server.domain.TaskDerivations
import com.mongodb.client.model.Updates
import io.ktor.http.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.json.*
import org.bson.Document
import org.bson.conversions.Bson
import java.time.*
import java.util.Date

private val VALID_URGENCY = setOf("asap", "today", "weekend", "scheduled", "flexible")
private val VALID_RATE_TYPE = setOf("hourly", "fixed")

/** Lenient ISO date parsing (instant, offset, local date-time, or date); null when unparseable. */
internal fun parseDate(raw: String?, zone: ZoneId): Date? {
    if (raw.isNullOrBlank()) return null
    val s = raw.trim()
    return runCatching { Date.from(Instant.parse(s)) }.getOrNull()
        ?: runCatching { Date.from(OffsetDateTime.parse(s).toInstant()) }.getOrNull()
        ?: runCatching { Date.from(LocalDateTime.parse(s).atZone(zone).toInstant()) }.getOrNull()
        ?: runCatching { Date.from(LocalDate.parse(s).atStartOfDay(zone).toInstant()) }.getOrNull()
}

private fun photosList(el: JsonElement?): List<String> {
    if (el == null || el is JsonNull) return emptyList()
    val arr = el as? JsonArray ?: badRequest("photos must be an array")
    if (arr.size > 20) badRequest("At most 20 photos are allowed")
    return arr.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: badRequest("photos must contain strings") }
}

private fun textField(body: JsonObject, key: String, max: Int): String? {
    val v = body.str(key) ?: return null
    if (v.length > max) badRequest("$key must be at most $max characters")
    return v
}

private fun viewerCoords(viewer: Document?): LatLng? {
    val loc = viewer?.doc("location") ?: return null
    val lat = loc.dbl("lat"); val lng = loc.dbl("lng")
    return if (lat != null && lng != null) LatLng(lat, lng) else null
}

private fun taskCoords(task: Document): LatLng {
    val loc = task.doc("location")
    return Geo.resolveCoordinates(loc?.dbl("lat"), loc?.dbl("lng"), loc?.str("neighborhood"))
}

fun Route.taskRoutes(ctx: AppContext) = with(ctx) {

    fun enrich(
        task: Document, users: Map<String, Document>, myBidStatus: String?, hasApplied: Boolean,
        acceptedCount: Int?, viewer: LatLng?,
    ): JsonObject {
        val base = mappers.task(task)!!
        val loc = base["location"] as JsonObject
        val distance = if (viewer != null) Geo.formatDistanceLabel(Geo.haversineKm(viewer, taskCoords(task))) else loc.str("distance") ?: ""
        val assignedId = task.str("assignedHelperId")
        val spotsTotal = task.int("spotsTotal")
        return JsonObject(base + mapOf(
            "location" to JsonObject(loc + ("distance" to JsonPrimitive(distance))),
            "poster" to (posterSummary(users[task.str("posterId")]) ?: JsonNull),
            "assignedHelper" to (if (!assignedId.isNullOrEmpty()) posterSummary(users[assignedId]) ?: JsonNull else JsonNull),
            "hasApplied" to JsonPrimitive(hasApplied),
            "myBidStatus" to JsonPrimitive(myBidStatus),
            "spotsFilled" to (if (spotsTotal != null && spotsTotal != 0) jsNumber(acceptedCount ?: 0) else jsNumber(task.int("spotsFilled"))),
        ))
    }

    get("/api/tasks") {
        val qp = call.request.queryParameters
        val uid = call.userId
        val tasks = store.listTasks(
            qp["category"], qp["posterId"], qp["urgency"], qp["maxBudget"]?.toDoubleOrNull(), qp["status"], qp["assignedHelperId"],
        )
        val ids = tasks.map { it.id() }
        val users = store.getUsersByIds(tasks.flatMap { listOf(it.str("posterId"), it.str("assignedHelperId")) })
        val statuses = if (uid != null) store.bidStatusesForHelper(uid, ids) else emptyMap()
        val accepted = store.acceptedBidCounts(tasks.filter { (it.int("spotsTotal") ?: 0) != 0 }.map { it.id() })

        val qLat = qp["lat"]; val qLng = qp["lng"]
        val viewer = if (qLat != null && qLng != null) {
            val lat = qLat.trim().toDoubleOrNull(); val lng = qLng.trim().toDoubleOrNull()
            if (lat != null && lng != null) LatLng(lat, lng) else null
        } else if (uid != null) viewerCoords(users[uid] ?: store.getUser(uid)) else null

        call.respond(JsonArray(tasks.map { t ->
            enrich(t, users, statuses[t.id()], statuses.containsKey(t.id()), accepted[t.id()], viewer)
        }))
    }

    get("/api/tasks/{id}") {
        val uid = call.userId
        val task = store.getTask(call.pathParam("id")) ?: notFound("Task not found")
        val users = store.getUsersByIds(listOf(task.str("posterId"), task.str("assignedHelperId"), uid))
        val myBid = if (uid != null) store.bidByTaskAndHelper(task.id(), uid) else null
        val accepted = if ((task.int("spotsTotal") ?: 0) != 0) store.acceptedBidCounts(listOf(task.id()))[task.id()] ?: 0 else null
        val viewer = if (uid != null) viewerCoords(users[uid]) else null
        call.respond(enrich(task, users, myBid?.str("status"), myBid != null, accepted, viewer))
    }

    post("/api/tasks/{id}/request-completion") {
        val uid = call.requireUserId()
        val task = store.getTask(call.pathParam("id")) ?: notFound("Task not found")
        if (task.str("assignedHelperId") != uid) forbidden("Not authorized")
        val posterId = task.str("posterId")!!
        val conv = store.findOrCreateConversation(uid, posterId, task.id(), task.str("title"))
        val message = postMessage(
            conv, uid, posterId, "This person has marked this task as completed. Is it completed?",
            "completion_request", Document("taskId", task.id()), updatePreview = false,
        )
        call.respond(message)
    }

    post("/api/tasks/{id}/complete") {
        val uid = call.requireUserId()
        val body = call.jsonBody()
        val task = store.getTask(call.pathParam("id")) ?: notFound("Task not found")
        if (task.str("status") == "completed") badRequest("Task is already completed")
        if (task.str("posterId") != uid) forbidden("Not authorized (poster mismatch)")
        val helperId = task.str("assignedHelperId")
        if (helperId.isNullOrEmpty()) badRequest("Task has no assigned helper")
        val rating = body["rating"].toNumberJs()
        if (rating == null || rating < 1 || rating > 5) badRequest("Valid rating required")
        val feedback = body.str("feedback")?.take(2000)

        // Atomic transition guards against double completion (and double rating) under concurrency.
        val updated = store.mongo.tasks.findOneAndUpdate(
            com.mongodb.client.model.Filters.and(
                com.mongodb.client.model.Filters.eq("_id", task.id()),
                com.mongodb.client.model.Filters.ne("status", "completed"),
            ),
            Updates.set("status", "completed"),
            com.mongodb.client.model.FindOneAndUpdateOptions().returnDocument(com.mongodb.client.model.ReturnDocument.AFTER),
        ) ?: badRequest("Task is already completed")

        val review = store.createReviewAndRecompute(task.id(), uid, helperId, rating, feedback)

        val conv = store.findOrCreateConversation(uid, helperId, task.id(), task.str("title"))
        store.markCompletionRequestResolved(conv.id(), task.id())
        postMessage(conv, uid, helperId, "Task marked as completed with a ${jsNumberText(rating)}-star rating!", "system", updatePreview = false)

        hub.broadcastUserUpdate(helperId)
        call.respond(buildJsonObject {
            put("task", mappers.task(updated)!!)
            put("review", mappers.review(review))
        })
    }

    post("/api/tasks") {
        val uid = call.requireUserId()
        val body = call.jsonBody()
        if (!body["title"].truthy()) badRequest("title is required")
        val title = textField(body, "title", 200)!!
        val description = textField(body, "description", 5000)

        val spotsTotal = (body["spotsTotal"].parseIntJs()?.takeIf { it != 0 } ?: 1).coerceIn(1, 20)
        val category = body.str("category")?.takeIf { it.isNotEmpty() }
        val urgency = body.str("urgency")?.takeIf { it.isNotEmpty() }
        if (urgency != null && urgency !in VALID_URGENCY) badRequest("Invalid urgency")
        val rateType = body.str("rateType")?.takeIf { it.isNotEmpty() }
        if (rateType != null && rateType !in VALID_RATE_TYPE) badRequest("Invalid rateType")

        val hourlyRate = body["hourlyRate"].toNumberJs()
        val fixedPrice = body["fixedPrice"].toNumberJs()
        val estimatedHours = body["estimatedHours"].toNumberJs()
        listOf(hourlyRate, fixedPrice, estimatedHours).forEach { if (it != null && (it < 0 || it > 10_000_000)) badRequest("Amounts must be between 0 and 10000000") }

        val categories = store.getCategories().map { com.helperr.server.domain.Category(it.id(), it.str("label") ?: "", it.str("icon")) }
        val badges = TaskDerivations.badges(category, urgency, spotsTotal, categories)
        val econ = TaskDerivations.economics(rateType, hourlyRate, fixedPrice, estimatedHours, spotsTotal)

        val poster = store.getUser(uid)
        val posterLoc = poster?.doc("location")
        val reqLoc = body.obj("location") ?: JsonObject(emptyMap())
        fun pick(key: String): String = reqLoc[key].takeIf { it.truthy() }?.let { (it as JsonPrimitive).content }
            ?: posterLoc?.str(key)?.takeIf { it.isNotEmpty() } ?: ""
        val neighborhood = pick("neighborhood").ifEmpty { "Nearby" }.take(100)
        var lat = if (!reqLoc.isNullOrMissing("lat")) reqLoc["lat"].toNumberJs() else posterLoc?.dbl("lat")
        var lng = if (!reqLoc.isNullOrMissing("lng")) reqLoc["lng"].toNumberJs() else posterLoc?.dbl("lng")
        if (lat == null || lng == null || lat !in -90.0..90.0 || lng !in -180.0..180.0) {
            val c = Geo.resolveCoordinates(null, null, neighborhood)
            lat = c.lat; lng = c.lng
        }
        val location = Document("neighborhood", neighborhood).append("distance", "").append("lat", lat).append("lng", lng)

        val doc = Document("_id", newId())
            .append("posterId", uid)
            .append("title", title)
            .append("description", description ?: "")
            .append("category", category ?: "handymen")
            .append("status", "open")
            .append("urgency", urgency ?: "today")
            .append("scheduledDate", parseDate(body.str("scheduledDate"), config.zone))
            .append("rateType", rateType ?: "hourly")
            .append("hourlyRate", if (body.isNullOrMissing("hourlyRate")) 50.0 else hourlyRate)
            .append("fixedPrice", fixedPrice?.takeIf { !body.isNullOrMissing("fixedPrice") })
            .append("estimatedHours", if (body.isNullOrMissing("estimatedHours")) 2.0 else estimatedHours)
            .append("location", location)
            .append("badges", badges.toBson())
            .append("photos", photosList(body["photos"]))
            .append("applicantCount", 0)
            .append("applicantAvatars", emptyList<Any>())
            .append("assignedHelperId", null)
            .append("createdAt", Date())
            .append("payLabel", econ.payLabel)
            .append("payExtra", econ.payExtra)
            .append("rateUnit", econ.rateUnit)
            .append("actionLabel", econ.actionLabel)
            .append("spotsTotal", econ.spotsTotal)
            .append("spotsFilled", econ.spotsFilled)
            .append("spotsAccepted", 0)
        store.insertTask(doc)
        store.incrementTasksThisWeek()

        val taskJson = mappers.task(doc)!!
        hub.broadcastUrgentTaskRadar(taskJson, userJson(poster), location)
        call.respond(HttpStatusCode.Created, JsonObject(taskJson + ("poster" to (posterSummary(poster) ?: JsonNull))))
    }

    patch("/api/tasks/{id}") {
        val uid = call.requireUserId()
        val id = call.pathParam("id")
        val body = call.jsonBody()
        val task = store.getTask(id) ?: notFound("Task not found")
        if (task.str("posterId") != uid) forbidden("Only the task poster can edit this task")

        val updates = mutableListOf<Bson>()
        textField(body, "title", 200)?.let { if (it.isBlank()) badRequest("title is required"); updates += Updates.set("title", it) }
        if (body.has("description")) updates += Updates.set("description", textField(body, "description", 5000) ?: "")
        if (body.has("category")) updates += Updates.set("category", body.str("category")?.take(40))
        if (body.has("urgency")) {
            val u = body.str("urgency")
            if (u != null && u !in VALID_URGENCY) badRequest("Invalid urgency")
            updates += Updates.set("urgency", u)
        }
        if (body.has("rateType")) {
            val r = body.str("rateType")
            if (r != null && r !in VALID_RATE_TYPE) badRequest("Invalid rateType")
            updates += Updates.set("rateType", r)
        }
        for (k in listOf("hourlyRate", "fixedPrice", "estimatedHours")) {
            if (body.has(k)) {
                val v = body[k].toNumberJs()
                if (v != null && (v < 0 || v > 10_000_000)) badRequest("Amounts must be between 0 and 10000000")
                updates += Updates.set(k, v)
            }
        }
        if (body["photos"] is JsonArray) updates += Updates.set("photos", photosList(body["photos"]))
        body.obj("location")?.let { loc ->
            if (loc.has("neighborhood")) updates += Updates.set("location.neighborhood", loc.str("neighborhood")?.take(100) ?: "")
            if (loc.has("distance")) updates += Updates.set("location.distance", loc.str("distance")?.take(40) ?: "")
            val lat = loc["lat"].toNumberJs(); val lng = loc["lng"].toNumberJs()
            if (lat != null && lng != null && lat in -90.0..90.0 && lng in -180.0..180.0) {
                updates += Updates.set("location.lat", lat); updates += Updates.set("location.lng", lng)
            }
        }
        if (body.has("scheduledDate")) updates += Updates.set("scheduledDate", parseDate(body.str("scheduledDate"), config.zone))

        val updated = if (updates.isEmpty()) task else store.updateTask(id, Updates.combine(updates)) ?: notFound("Task not found")
        call.respond(mappers.task(updated)!!)
    }

    delete("/api/tasks/{id}") {
        val uid = call.requireUserId()
        val id = call.pathParam("id")
        val body = runCatching { call.jsonBody() }.getOrElse { JsonObject(emptyMap()) }
        val task = store.getTask(id) ?: notFound("Task not found")
        if (task.str("posterId") != uid) forbidden("Only the task poster can delete this task")

        val helperId = task.str("assignedHelperId")
        if (!helperId.isNullOrEmpty()) {
            val reason = (body.str("reason")?.takeIf { it.isNotEmpty() } ?: call.request.queryParameters["reason"] ?: "").trim()
            if (reason.length < 10) badRequest("Reason must be at least 10 characters since this task is already assigned.")
            if (reason.length > 2000) badRequest("Reason must be at most 2000 characters")
            store.findConversationBetween(uid, helperId)?.let { conv ->
                postMessage(conv, uid, helperId, "Task \"${task.str("title")}\" was deleted by the poster.\n\nReason: \"$reason\"", "system")
            }
        }
        store.deleteTaskCascade(id)
        call.respond(buildJsonObject { put("success", true) })
    }

    post("/api/tasks/{id}/unassign") {
        val uid = call.requireUserId()
        val id = call.pathParam("id")
        val body = call.jsonBody()
        val task = store.getTask(id) ?: notFound("Task not found")
        if (task.str("assignedHelperId") != uid) forbidden("You are not assigned to this task")
        val reason = (body.str("reason") ?: "").trim()
        if (reason.length < 20) badRequest("Reason must be at least 20 characters")
        if (reason.length > 2000) badRequest("Reason must be at most 2000 characters")

        store.updateTask(id, Updates.set("assignedHelperId", null))
        store.bidByTaskAndHelper(id, uid)?.let { bid ->
            val wasAccepted = bid.str("status") == "accepted"
            store.setBidStatus(bid.id(), "withdrawn")
            if (wasAccepted && (task.int("spotsTotal") ?: 0) != 0) store.releaseSpot(id)
        }
        val posterId = task.str("posterId")!!
        store.findConversationBetween(uid, posterId)?.let { conv ->
            postMessage(conv, uid, posterId, "Unassigned from \"${task.str("title")}\".\n\nReason: \"$reason\"", "system")
        }
        call.respond(buildJsonObject { put("success", true) })
    }
}

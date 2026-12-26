package com.helperr.server.db

import com.helperr.server.*
import com.helperr.server.domain.Geo
import com.helperr.server.domain.LatLng
import com.mongodb.client.model.*
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import org.bson.Document
import org.bson.conversions.Bson
import java.util.Date
import java.util.regex.Pattern

/** All MongoDB data access. Returns raw documents; routes map them via [Mappers]. */
class Store(val mongo: Mongo) {

    // ── Users ────────────────────────────────────────────────
    suspend fun getUser(id: String?): Document? =
        if (id.isNullOrEmpty()) null else mongo.users.find(Filters.eq("_id", id)).limit(1).firstOrNull()

    suspend fun getUsersByIds(ids: Collection<String?>): Map<String, Document> {
        val clean = ids.filterNotNull().filter { it.isNotEmpty() }.toSet()
        if (clean.isEmpty()) return emptyMap()
        return mongo.users.find(Filters.`in`("_id", clean)).toList().associateBy { it.id() }
    }

    suspend fun getUserByEmail(email: String): Document? =
        mongo.users.find(Filters.eq("email", email)).limit(1).firstOrNull()

    suspend fun getUserByGoogleIdOrEmail(googleId: String, email: String): Document? =
        mongo.users.find(Filters.or(Filters.eq("googleId", googleId), Filters.eq("email", email))).limit(1).firstOrNull()

    suspend fun insertUser(doc: Document) {
        mongo.users.insertOne(doc)
    }

    suspend fun updateUser(id: String, set: Document, unset: List<String> = emptyList()): Document? {
        val updates = mutableListOf<Bson>()
        set.forEach { (k, v) -> updates += Updates.set(k, v) }
        unset.forEach { updates += Updates.unset(it) }
        if (updates.isEmpty()) return getUser(id)
        return mongo.users.findOneAndUpdate(
            Filters.eq("_id", id), Updates.combine(updates),
            FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER),
        )
    }

    private fun containsRegex(text: String): Pattern = Pattern.compile(Pattern.quote(text), Pattern.CASE_INSENSITIVE)

    private val helperSort = Sorts.orderBy(Sorts.descending("isVerified"), Sorts.descending("rating"), Sorts.descending("reviewCount"))

    suspend fun findHelpers(category: String?, neighborhood: String?, q: String?): List<Document> {
        val clauses = mutableListOf<Bson>()
        if (!category.isNullOrEmpty() && category != "all") clauses += Filters.eq("category", category)
        if (!neighborhood.isNullOrEmpty()) clauses += Filters.regex("location.neighborhood", containsRegex(neighborhood))
        val query = q?.trim()
        if (!query.isNullOrEmpty()) {
            val rx = containsRegex(query)
            clauses += Filters.or(
                Filters.regex("name", rx), Filters.regex("bio", rx),
                Filters.regex("category", rx), Filters.regex("skills", rx),
            )
        }
        val filter = if (clauses.isEmpty()) Filters.empty() else Filters.and(clauses)
        return mongo.users.find(filter).sort(helperSort).limit(500).toList()
    }

    /** Online users (by id) within 100 km of the point who have the radar enabled. */
    suspend fun radarCandidates(onlineIds: Collection<String>, excludeUserId: String?, lat: Double, lng: Double): List<Document> {
        val ids = onlineIds.filter { it != excludeUserId }
        if (ids.isEmpty()) return emptyList()
        val projection = Projections.include("location", "radarRadius", "radarEnabled", "name", "geo")
        if (mongo.inMemory) {
            // The embedded server has no 2dsphere support: filter by distance in process (online users only, so small).
            val origin = LatLng(lat, lng)
            return mongo.users.find(Filters.and(Filters.`in`("_id", ids), Filters.ne("radarEnabled", false)))
                .projection(projection).toList()
                .filter { u ->
                    val c = (u.get("geo", Document::class.java)?.get("coordinates") as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() }
                    c != null && c.size == 2 && Geo.haversineKm(origin, LatLng(c[1], c[0])) <= 100.0
                }
        }
        return mongo.users.find(
            Filters.and(
                Filters.`in`("_id", ids),
                Filters.ne("radarEnabled", false),
                Filters.geoWithinCenterSphere("geo", lng, lat, 100.0 / 6378.1),
            )
        ).projection(projection).toList()
    }

    // ── Tasks ────────────────────────────────────────────────
    suspend fun getTask(id: String?): Document? =
        if (id.isNullOrEmpty()) null else mongo.tasks.find(Filters.eq("_id", id)).limit(1).firstOrNull()

    suspend fun getTasksByIds(ids: Collection<String>): Map<String, Document> {
        if (ids.isEmpty()) return emptyMap()
        return mongo.tasks.find(Filters.`in`("_id", ids.toSet())).projection(Projections.include("posterId")).toList().associateBy { it.id() }
    }

    suspend fun listTasks(
        category: String?, posterId: String?, urgency: String?, maxBudget: Double?, status: String?, assignedHelperId: String?,
    ): List<Document> {
        val clauses = mutableListOf<Bson>()
        if (!category.isNullOrEmpty() && category != "all") clauses += Filters.eq("category", category)
        if (!posterId.isNullOrEmpty()) clauses += Filters.eq("posterId", posterId)
        if (!urgency.isNullOrEmpty()) clauses += Filters.eq("urgency", urgency)
        if (maxBudget != null && maxBudget != 0.0 && !maxBudget.isNaN()) clauses += Filters.lte("hourlyRate", maxBudget)
        if (!status.isNullOrEmpty()) clauses += Filters.eq("status", status)
        if (!assignedHelperId.isNullOrEmpty()) clauses += Filters.eq("assignedHelperId", assignedHelperId)
        val filter = if (clauses.isEmpty()) Filters.empty() else Filters.and(clauses)
        return mongo.tasks.find(filter).sort(Sorts.descending("createdAt")).limit(1000).toList()
    }

    suspend fun insertTask(doc: Document) {
        mongo.tasks.insertOne(doc)
    }

    suspend fun updateTask(id: String, update: Bson): Document? = mongo.tasks.findOneAndUpdate(
        Filters.eq("_id", id), update, FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER),
    )

    suspend fun incApplicantCount(taskId: String, delta: Int) {
        val filter = if (delta < 0) Filters.and(Filters.eq("_id", taskId), Filters.gt("applicantCount", 0)) else Filters.eq("_id", taskId)
        mongo.tasks.updateOne(filter, Updates.inc("applicantCount", delta))
    }

    /** Atomically claims one spot on a multi-spot task. Returns false when already full. */
    suspend fun reserveSpot(taskId: String): Boolean {
        val filter = Filters.and(
            Filters.eq("_id", taskId),
            Filters.expr(Document("\$lt", listOf(Document("\$ifNull", listOf("\$spotsAccepted", 0)), "\$spotsTotal"))),
        )
        return mongo.tasks.updateOne(filter, Updates.inc("spotsAccepted", 1)).modifiedCount > 0
    }

    suspend fun releaseSpot(taskId: String) {
        mongo.tasks.updateOne(
            Filters.and(Filters.eq("_id", taskId), Filters.gt("spotsAccepted", 0)),
            Updates.inc("spotsAccepted", -1),
        )
    }

    suspend fun deleteTaskCascade(taskId: String) {
        val bidIds = mongo.bids.find(Filters.eq("taskId", taskId)).projection(Projections.include("_id")).toList().map { it.id() }
        if (bidIds.isNotEmpty()) {
            mongo.messages.updateMany(Filters.`in`("bidId", bidIds), Updates.unset("bidId"))
            mongo.bids.deleteMany(Filters.eq("taskId", taskId))
        }
        mongo.tasks.deleteOne(Filters.eq("_id", taskId))
    }

    // ── Bids ─────────────────────────────────────────────────
    suspend fun getBid(id: String): Document? = mongo.bids.find(Filters.eq("_id", id)).limit(1).firstOrNull()

    suspend fun getBidsByIds(ids: Collection<String>): Map<String, Document> {
        if (ids.isEmpty()) return emptyMap()
        return mongo.bids.find(Filters.`in`("_id", ids.toSet())).toList().associateBy { it.id() }
    }

    suspend fun bidsForTask(taskId: String): List<Document> =
        mongo.bids.find(Filters.eq("taskId", taskId)).sort(Sorts.ascending("createdAt")).toList()

    suspend fun bidByTaskAndHelper(taskId: String, helperId: String): Document? =
        mongo.bids.find(Filters.and(Filters.eq("taskId", taskId), Filters.eq("helperId", helperId))).limit(1).firstOrNull()

    /** taskId → status of the helper's bid on each of the given tasks. */
    suspend fun bidStatusesForHelper(helperId: String, taskIds: Collection<String>): Map<String, String?> {
        if (taskIds.isEmpty()) return emptyMap()
        return mongo.bids.find(Filters.and(Filters.eq("helperId", helperId), Filters.`in`("taskId", taskIds.toSet())))
            .projection(Projections.include("taskId", "status")).toList()
            .associate { (it.str("taskId") ?: "") to it.str("status") }
    }

    suspend fun acceptedBidCounts(taskIds: Collection<String>): Map<String, Int> {
        if (taskIds.isEmpty()) return emptyMap()
        return mongo.bids.aggregate<Document>(
            listOf(
                Aggregates.match(Filters.and(Filters.`in`("taskId", taskIds.toSet()), Filters.eq("status", "accepted"))),
                Aggregates.group("\$taskId", Accumulators.sum("n", 1)),
            )
        ).toList().associate { it.id() to (it.int("n") ?: 0) }
    }

    suspend fun insertBid(doc: Document) {
        mongo.bids.insertOne(doc)
    }

    suspend fun setBidStatus(id: String, status: String, onlyIfNot: String? = null): Document? {
        val filter = if (onlyIfNot != null) Filters.and(Filters.eq("_id", id), Filters.ne("status", onlyIfNot)) else Filters.eq("_id", id)
        return mongo.bids.findOneAndUpdate(filter, Updates.set("status", status), FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER))
    }

    /** Deletes the bid only if it is still pending; returns whether it was deleted. */
    suspend fun deletePendingBid(id: String): Boolean =
        mongo.bids.deleteOne(Filters.and(Filters.eq("_id", id), Filters.eq("status", "pending"))).deletedCount > 0

    // ── Conversations ────────────────────────────────────────
    fun pairKey(a: String, b: String): String = if (a < b) "$a|$b" else "$b|$a"

    suspend fun getConversation(id: String): Document? =
        mongo.conversations.find(Filters.eq("_id", id)).limit(1).firstOrNull()

    suspend fun findConversationBetween(a: String, b: String): Document? =
        mongo.conversations.find(Filters.eq("pairKey", pairKey(a, b))).limit(1).firstOrNull()

    suspend fun conversationsForUser(userId: String): List<Document> =
        mongo.conversations.find(Filters.eq("participants", userId)).sort(Sorts.descending("lastMessageAt")).toList()

    /** Race-safe: the unique pairKey index guarantees one conversation per pair of users. */
    suspend fun findOrCreateConversation(userId: String, otherId: String, taskId: String?, taskTitle: String?): Document {
        findConversationBetween(userId, otherId)?.let { return it }
        val sorted = listOf(userId, otherId).sorted()
        val doc = Document("_id", newId())
            .append("pairKey", pairKey(userId, otherId))
            .append("participants", sorted)
            .append("taskId", taskId)
            .append("taskTitle", taskTitle)
            .append("lastMessage", "")
            .append("lastMessageAt", Date())
            .append("escrowAmount", 0)
            .append("lastSenderId", null)
            .append("createdAt", Date())
        return try {
            mongo.conversations.insertOne(doc)
            doc
        } catch (e: Exception) {
            if (e.isDuplicateKey()) findConversationBetween(userId, otherId) ?: throw e else throw e
        }
    }

    suspend fun updateLastMessage(conversationId: String, content: String, at: Date, senderId: String?) {
        mongo.conversations.updateOne(
            Filters.eq("_id", conversationId),
            Updates.combine(Updates.set("lastMessage", content), Updates.set("lastMessageAt", at), Updates.set("lastSenderId", senderId)),
        )
    }

    // ── Messages ─────────────────────────────────────────────
    suspend fun messagesForConversation(conversationId: String): List<Document> =
        mongo.messages.find(Filters.eq("conversationId", conversationId)).sort(Sorts.ascending("timestamp")).toList()

    suspend fun createMessage(
        conversationId: String, senderId: String, receiverId: String?, content: String?, type: String?,
        attachment: Any? = null, bidId: String? = null,
    ): Document {
        val doc = Document("_id", newId())
            .append("conversationId", conversationId)
            .append("senderId", senderId)
            .append("receiverId", receiverId)
            .append("content", content ?: "")
            .append("type", type?.takeIf { it.isNotEmpty() } ?: "text")
            .append("attachment", attachment)
            .append("timestamp", Date())
            .append("readAt", null)
        if (!bidId.isNullOrEmpty()) doc["bidId"] = bidId
        mongo.messages.insertOne(doc)
        return doc
    }

    suspend fun markCompletionRequestResolved(conversationId: String, taskId: String) {
        mongo.messages.updateMany(
            Filters.and(
                Filters.eq("conversationId", conversationId),
                Filters.eq("type", "completion_request"),
                Filters.or(Filters.eq("attachment.taskId", taskId), Filters.eq("attachment", null)),
            ),
            Updates.set("subtext", "resolved"),
        )
    }

    // ── Reviews ──────────────────────────────────────────────
    suspend fun createReviewAndRecompute(taskId: String, reviewerId: String, revieweeId: String, rating: Double, feedback: String?): Document {
        val review = Document("_id", newId())
            .append("taskId", taskId)
            .append("reviewerId", reviewerId)
            .append("revieweeId", revieweeId)
            .append("rating", rating)
            .append("feedback", feedback)
            .append("createdAt", Date())
        mongo.reviews.insertOne(review)

        val agg = mongo.reviews.aggregate<Document>(
            listOf(
                Aggregates.match(Filters.eq("revieweeId", revieweeId)),
                Aggregates.group(null, Accumulators.avg("avg", "\$rating"), Accumulators.sum("count", 1)),
            )
        ).firstOrNull()
        val avg = agg?.dbl("avg") ?: rating
        val count = agg?.int("count") ?: 1
        mongo.users.updateOne(
            Filters.eq("_id", revieweeId),
            Updates.combine(
                Updates.set("rating", Math.round(avg * 100) / 100.0),
                Updates.set("reviewCount", count),
                Updates.inc("completedJobs", 1),
            ),
        )
        return review
    }

    // ── Stats & categories ───────────────────────────────────
    suspend fun getStats(): Document? = mongo.stats.find(Filters.eq("_id", "global")).limit(1).firstOrNull()

    suspend fun incrementTasksThisWeek() {
        mongo.stats.updateOne(Filters.eq("_id", "global"), Updates.inc("tasksThisWeek", 1), UpdateOptions().upsert(true))
    }

    suspend fun getCategories(): List<Document> = mongo.categories.find().sort(Sorts.ascending("order")).toList()

    companion object {
        fun geoPoint(lat: Double, lng: Double): Document =
            Document("type", "Point").append("coordinates", listOf(lng, lat))

        fun geoFor(location: Document?): Document {
            val c = Geo.resolveCoordinates(location?.dbl("lat"), location?.dbl("lng"), location?.str("neighborhood"))
            return geoPoint(c.lat, c.lng)
        }
    }
}

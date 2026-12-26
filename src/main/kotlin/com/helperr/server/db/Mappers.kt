package com.helperr.server.db

import com.helperr.server.*
import com.helperr.server.domain.TaskDerivations
import kotlinx.serialization.json.*
import org.bson.Document
import java.time.ZoneId

/** Converts stored documents into the exact JSON shapes the mobile clients expect. */
class Mappers(private val zone: ZoneId) {

    fun user(d: Document?): JsonObject? {
        if (d == null) return null
        val loc = d.doc("location") ?: Document()
        val name = d.str("name")
        return buildJsonObject {
            put("id", d.id())
            put("name", name)
            put("shortName", d.str("shortName")?.takeIf { it.isNotEmpty() } ?: name)
            put("email", d.str("email"))
            put("avatar", d.str("avatar"))
            put("googleId", d.str("googleId"))
            put("authProvider", d.str("authProvider"))
            put("location", location(loc))
            put("isVerified", d.boolOrNull("isVerified") == true)
            put("memberSince", d.str("memberSince"))
            putNum("rating", d.dbl("rating"))
            putNum("reviewCount", d.int("reviewCount"))
            putNum("completedJobs", d.int("completedJobs"))
            putNum("onTimePayRate", d.int("onTimePayRate"))
            putNum("escrowBalance", d.dbl("escrowBalance") ?: 0.0)
            put("savedHelperIds", JsonArray(d.strList("savedHelperIds").map(::JsonPrimitive)))
            put("subscriptionActive", d.boolOrNull("subscriptionActive") == true)
            put("skills", JsonArray(d.strList("skills").map(::JsonPrimitive)))
            putNum("hourlyRate", d.dbl("hourlyRate"))
            put("ratePeriod", d.str("ratePeriod")?.takeIf { it.isNotEmpty() } ?: "hr")
            put("gender", d.str("gender") ?: "")
            putNum("age", d.int("age"))
            putNum("radarRadius", d.int("radarRadius") ?: 10)
            put("radarEnabled", d.boolOrNull("radarEnabled") != false)
            put("bio", d.str("bio") ?: "")
            d.str("category")?.takeIf { it.isNotEmpty() }?.let { put("category", it) }
            d.str("distance")?.takeIf { it.isNotEmpty() }?.let { put("distance", it) }
            d.boolOrNull("available")?.let { put("available", it) }
        }
    }

    private fun location(loc: Document) = buildJsonObject {
        put("neighborhood", loc.str("neighborhood") ?: "")
        put("city", loc.str("city") ?: "")
        put("state", loc.str("state") ?: "")
        put("zip", loc.str("zip") ?: "")
        putNum("lat", loc.dbl("lat"))
        putNum("lng", loc.dbl("lng"))
    }

    fun publicUser(u: JsonObject?): JsonObject? {
        if (u == null) return null
        return JsonObject(PUBLIC_FIELDS.associateWith { u[it] ?: JsonNull })
    }

    fun posterSummary(u: JsonObject?): JsonObject? {
        if (u == null) return null
        return buildJsonObject {
            put("id", u["id"] ?: JsonNull)
            put("name", u["name"] ?: JsonNull)
            put("shortName", u["shortName"].takeIf { it.truthy() } ?: u["name"] ?: JsonNull)
            put("avatar", u["avatar"] ?: JsonNull)
            put("isVerified", u["isVerified"] ?: JsonNull)
            put("rating", u["rating"] ?: JsonNull)
        }
    }

    fun task(d: Document?): JsonObject? {
        if (d == null) return null
        val loc = d.doc("location") ?: Document()
        val scheduled = d.date("scheduledDate")
        val created = d.date("createdAt")
        return buildJsonObject {
            put("id", d.id())
            put("posterId", d.str("posterId"))
            put("title", d.str("title"))
            put("description", d.str("description") ?: "")
            put("category", d.str("category"))
            put("status", d.str("status"))
            put("urgency", d.str("urgency"))
            put("scheduledDate", scheduled?.let { isoString(it) })
            put("rateType", d.str("rateType"))
            putNum("hourlyRate", d.dbl("hourlyRate"))
            putNum("fixedPrice", d.dbl("fixedPrice"))
            putNum("estimatedHours", d.dbl("estimatedHours"))
            put("location", buildJsonObject {
                put("neighborhood", loc.str("neighborhood") ?: "")
                put("distance", loc.str("distance") ?: "")
                putNum("lat", loc.dbl("lat"))
                putNum("lng", loc.dbl("lng"))
            })
            put("badges", d["badges"].toJson().takeIf { it is JsonArray } ?: JsonArray(emptyList()))
            put("photos", d["photos"].toJson().takeIf { it is JsonArray } ?: JsonArray(emptyList()))
            putNum("applicantCount", d.int("applicantCount") ?: 0)
            put("applicantAvatars", d["applicantAvatars"].toJson().takeIf { it is JsonArray } ?: JsonArray(emptyList()))
            put("assignedHelperId", d.str("assignedHelperId"))
            put("createdAt", created?.let { isoString(it) })
            put("postedAgo", TaskDerivations.postedAgo(created?.toInstant()))
            put("payLabel", d.str("payLabel"))
            put("payExtra", d.str("payExtra"))
            d.str("rateUnit")?.takeIf { it.isNotEmpty() }?.let { put("rateUnit", it) }
            put("scheduleInfo", TaskDerivations.scheduleInfo(d.str("urgency"), scheduled?.toInstant(), zone))
            d.int("spotsFilled")?.let { putNum("spotsFilled", it) }
            d.int("spotsTotal")?.let { putNum("spotsTotal", it) }
            d.str("actionLabel")?.takeIf { it.isNotEmpty() }?.let { put("actionLabel", it) }
        }
    }

    fun bid(d: Document?): JsonObject? {
        if (d == null) return null
        return buildJsonObject {
            put("id", d.id())
            put("taskId", d.str("taskId"))
            put("helperId", d.str("helperId"))
            putNum("proposedRate", d.dbl("proposedRate"))
            put("rateType", d.str("rateType"))
            put("message", d.str("message") ?: "")
            put("status", d.str("status"))
            put("createdAt", d.date("createdAt")?.let { isoString(it) })
        }
    }

    fun conversation(d: Document?): JsonObject? {
        if (d == null) return null
        return buildJsonObject {
            put("id", d.id())
            put("taskId", d.str("taskId"))
            put("participants", JsonArray(d.strList("participants").map(::JsonPrimitive)))
            put("taskTitle", d.str("taskTitle"))
            put("lastMessage", d.str("lastMessage") ?: "")
            put("lastMessageAt", d.date("lastMessageAt")?.let { isoString(it) })
            putNum("escrowAmount", d.dbl("escrowAmount") ?: 0.0)
            put("helperETA", d.str("helperETA"))
            put("helperDistance", d.str("helperDistance"))
            putNum("etaMinutes", d.int("etaMinutes"))
            put("lastSenderId", d.str("lastSenderId"))
        }
    }

    fun message(d: Document?): JsonObject? {
        if (d == null) return null
        return buildJsonObject {
            put("id", d.id())
            put("conversationId", d.str("conversationId"))
            put("senderId", d.str("senderId"))
            put("receiverId", d.str("receiverId"))
            put("content", d.str("content") ?: "")
            put("type", d.str("type"))
            d.str("subtext")?.takeIf { it.isNotEmpty() }?.let { put("subtext", it) }
            put("attachment", d["attachment"].toJson())
            put("bidId", d.str("bidId")?.takeIf { it.isNotEmpty() })
            put("timestamp", d.date("timestamp")?.let { isoString(it) })
            put("readAt", d.date("readAt")?.let { isoString(it) })
        }
    }

    fun review(d: Document): JsonObject = buildJsonObject {
        put("id", d.id())
        put("taskId", d.str("taskId"))
        put("reviewerId", d.str("reviewerId"))
        put("revieweeId", d.str("revieweeId"))
        putNum("rating", d.dbl("rating"))
        put("feedback", d.str("feedback"))
        put("createdAt", d.date("createdAt")?.let { isoString(it) })
    }

    companion object {
        val PUBLIC_FIELDS = listOf(
            "id", "name", "shortName", "avatar", "isVerified", "rating", "reviewCount", "completedJobs",
            "bio", "skills", "hourlyRate", "ratePeriod", "gender", "age", "location", "memberSince",
        )
    }
}

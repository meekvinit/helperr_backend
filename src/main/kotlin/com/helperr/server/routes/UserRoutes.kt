package com.helperr.server.routes

import com.helperr.server.*
import com.helperr.server.domain.TaskDerivations
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.json.*
import org.bson.Document

private val NAME_RX = Regex("^[A-Za-z0-9@. ]+$")
private val BROADCAST_FIELDS = listOf("name", "bio", "skills", "hourlyRate", "ratePeriod", "gender", "age")

private fun stringList(el: JsonElement?, maxItems: Int, maxLen: Int, field: String): List<String> {
    val arr = el as? JsonArray ?: badRequest("$field must be an array")
    if (arr.size > maxItems) badRequest("$field can have at most $maxItems items")
    return arr.map {
        val s = (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.content?.trim() ?: badRequest("$field must contain strings")
        if (s.length > maxLen) badRequest("$field items must be at most $maxLen characters")
        s
    }
}

fun Route.userRoutes(ctx: AppContext) = with(ctx) {
    get("/api/users/{id}") {
        val user = store.getUser(call.pathParam("id")) ?: notFound("User not found")
        call.respond((if (call.userId == user.id()) userJson(user) else publicUserJson(user))!!)
    }

    patch("/api/users/{id}") {
        val uid = call.requireUserId()
        val id = call.pathParam("id")
        if (uid != id) forbidden("You can only update your own profile")
        val body = call.jsonBody()

        val set = Document()
        val unset = mutableListOf<String>()

        if (body.has("name")) {
            val name = (body.str("name") ?: "").trim()
            if (name.isEmpty()) badRequest("Name cannot be empty")
            if (!NAME_RX.matches(name)) badRequest("Name contains disallowed characters")
            if (name.contains("  ")) badRequest("Name cannot contain consecutive spaces")
            if (name.length > 80) badRequest("Name must be at most 80 characters")
            set["name"] = name
            set["shortName"] = TaskDerivations.shortName(name)
        }
        if (body.has("gender")) {
            val g = (body["gender"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.take(30) ?: ""
            set["gender"] = g
        }
        if (body.has("age")) {
            val raw = body["age"]
            if (raw == null || raw is JsonNull || (raw as? JsonPrimitive)?.content == "") {
                set["age"] = null
            } else {
                val n = raw.parseIntJs()
                if (n == null || n < 1 || n > 120) badRequest("Age must be a valid number between 1 and 120")
                set["age"] = n
            }
        }
        if (body.has("radarRadius")) {
            val n = body["radarRadius"].parseIntJs()
            if (n != null && n in 1..100) set["radarRadius"] = n
        }
        if (body.has("radarEnabled")) set["radarEnabled"] = body.bool("radarEnabled") != false
        if (body.has("bio")) {
            val bio = body.str("bio") ?: ""
            if (bio.length > 1000) badRequest("Bio must be at most 1000 characters")
            set["bio"] = bio
        }
        if (body.has("skills")) set["skills"] = if (body.isNullOrMissing("skills")) emptyList<String>() else stringList(body["skills"], 30, 50, "skills")
        if (body.has("savedHelperIds")) {
            set["savedHelperIds"] = if (body.isNullOrMissing("savedHelperIds")) emptyList<String>()
            else stringList(body["savedHelperIds"], 500, 64, "savedHelperIds").distinct()
        }
        if (body.has("hourlyRate")) {
            if (body.isNullOrMissing("hourlyRate")) set["hourlyRate"] = null
            else {
                val r = body["hourlyRate"].toNumberJs() ?: badRequest("hourlyRate must be a number")
                if (r < 0 || r > 1_000_000) badRequest("hourlyRate is out of range")
                set["hourlyRate"] = r
            }
        }
        if (body.has("ratePeriod")) {
            val p = body.str("ratePeriod")
            if (p != "hr" && p != "day") badRequest("ratePeriod must be 'hr' or 'day'")
            set["ratePeriod"] = p
        }
        if (body.has("available")) set["available"] = body.bool("available")
        if (body.has("category")) set["category"] = body.str("category")?.take(40)
        body.obj("location")?.let { loc ->
            val current = store.getUser(id)?.doc("location") ?: Document()
            val merged = Document(current)
            for (f in listOf("neighborhood", "city", "state", "zip")) {
                if (loc.has(f)) {
                    val v = loc.str(f)?.take(100) ?: ""
                    set["location.$f"] = v; merged[f] = v
                }
            }
            for (f in listOf("lat", "lng")) {
                if (loc.has(f)) {
                    val v = loc[f].toNumberJs()
                    val ok = v != null && (if (f == "lat") v in -90.0..90.0 else v in -180.0..180.0)
                    set["location.$f"] = if (ok) v else null; merged[f] = if (ok) v else null
                }
            }
            if (loc.keys.any { it in setOf("neighborhood", "lat", "lng") }) set["geo"] = com.helperr.server.db.Store.geoFor(merged)
        }

        val user = store.updateUser(id, set, unset) ?: notFound("User not found")
        val json = userJson(user)!!
        if (BROADCAST_FIELDS.any { body.has(it) }) {
            hub.broadcastUserUpdate(user.id(), buildJsonObject {
                for (k in listOf("name", "shortName", "avatar", "bio", "skills", "hourlyRate", "ratePeriod", "gender", "age")) {
                    put(k, json[k] ?: JsonNull)
                }
            })
        }
        call.respond(json)
    }

    get("/api/users/{id}/saved-helpers") {
        val uid = call.requireUserId()
        val id = call.pathParam("id")
        if (uid != id) forbidden("Forbidden")
        val user = store.getUser(id) ?: notFound("User not found")
        val ids = user.strList("savedHelperIds")
        val byId = store.getUsersByIds(ids)
        call.respond(JsonArray(ids.distinct().mapNotNull { byId[it]?.let(::helperJson) }))
    }

    get("/api/helpers/search") {
        val q = (call.request.queryParameters["q"] ?: "").trim()
        if (q.isEmpty()) {
            call.respond(JsonArray(emptyList())); return@get
        }
        val qLower = q.lowercase()
        val users = store.findHelpers(call.request.queryParameters["category"], call.request.queryParameters["neighborhood"], q)
        val scored = users.map { d ->
            val h = helperJson(d)!!
            val fields = mutableListOf<String>()
            val matched = mutableListOf<String>()
            if ((d.str("name") ?: "").lowercase().contains(qLower)) fields += "name"
            if ((d.str("bio") ?: "").lowercase().contains(qLower)) fields += "bio"
            if (d.str("category")?.lowercase()?.contains(qLower) == true) fields += "category"
            d.strList("skills").forEach { if (it.lowercase().contains(qLower)) matched += it }
            if (matched.isNotEmpty()) fields += "skills"
            var score = 0.0
            if ("category" in fields) score += 10
            if ("name" in fields) score += 6
            score += matched.size * 5
            if ("bio" in fields) score += 3
            if (d.boolOrNull("isVerified") == true) score += 2
            score += d.dbl("rating") ?: 0.0
            score to JsonObject(h + mapOf(
                "matchInfo" to buildJsonObject {
                    put("fields", JsonArray(fields.map(::JsonPrimitive)))
                    put("matchedSkills", JsonArray(matched.distinct().map(::JsonPrimitive)))
                },
                "_score" to jsNumber(score),
            ))
        }
        call.respond(JsonArray(scored.sortedByDescending { it.first }.map { it.second }))
    }

    get("/api/helpers") {
        val qp = call.request.queryParameters
        call.respond(JsonArray(store.findHelpers(qp["category"], qp["neighborhood"], qp["q"]).map { helperJson(it)!! }))
    }
}

package com.helperr.server.routes

import com.helperr.server.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.json.*
import java.util.concurrent.atomic.AtomicReference

private class Cached<T>(val value: T, val at: Long)

fun Route.miscRoutes(ctx: AppContext) = with(ctx) {
    // Categories change only on deploy/seed; a short cache removes a DB round trip from every home-screen load.
    val categoriesCache = AtomicReference<Cached<JsonArray>?>(null)

    get("/api/stats") {
        val s = store.getStats()
        call.respond(buildJsonObject {
            for (k in listOf("tasksThisWeek", "avgHourlyRate", "avgFirstQuoteMinutes", "helpersOnline", "totalProsNearby")) {
                put(k, jsNumber((s?.get(k) as? Number) ?: 0))
            }
        })
    }

    get("/api/categories") {
        val now = System.currentTimeMillis()
        val cached = categoriesCache.get()
        val arr = if (cached != null && now - cached.at < 60_000) cached.value else {
            JsonArray(store.getCategories().map { c ->
                buildJsonObject { put("id", c.id()); put("label", c.str("label")); put("icon", c.str("icon")) }
            }).also { categoriesCache.set(Cached(it, now)) }
        }
        call.respond(arr)
    }

    get("/api/health") {
        call.respond(buildJsonObject {
            put("status", "ok")
            put("connections", hub.connectionCount.get())
        })
    }
}

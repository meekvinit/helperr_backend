package com.helperr.server.db

import com.helperr.server.domain.TaskDerivations
import com.mongodb.client.model.Filters
import com.mongodb.client.model.UpdateOptions
import com.mongodb.client.model.Updates
import org.bson.Document
import org.bson.conversions.Bson
import java.time.Instant
import java.util.Date

/**
 * Upserts the demo marketplace (fixed ids u2-u9, t1-t4, b1-b3) on every boot so
 * a fresh account has content to browse. Only seed-owned fields are overwritten;
 * real users live at other ids and are never touched.
 */
object Seed {
    private data class SeedUser(
        val id: String, val name: String, val shortName: String, val email: String, val avatar: String,
        val neighborhood: String, val zip: String, val lat: Double, val lng: Double,
        val isVerified: Boolean, val memberSince: String,
        val rating: Double, val reviewCount: Int, val completedJobs: Int, val onTimePayRate: Int,
        val subscriptionActive: Boolean = false, val skills: List<String> = emptyList(), val hourlyRate: Int? = null,
        val bio: String = "", val distance: String? = null, val category: String? = null, val available: Boolean? = null,
    )

    private const val AV = "https://lh3.googleusercontent.com/aida-public/"

    private val USERS = listOf(
        SeedUser("u2", "Priya Sharma", "Priya S.", "priya@helperr.test",
            AV + "AB6AXuBH4jovGDvfJuo0c6jn7iYP5dtTLzjOmSGUF7fS3SbTg9f38DIQWRy_UDIunhrE4VtTv5jL4I0begTwqeQmxiyepeWVjpo2ky-wiAA8OecFOtehr5IIsw4MRH3z9210Gy27szXqw4q3lyuU3tT3RsdlO1vhozEGvzAaSdofo-An2jj3Vog0Ewd7NgTqP6XYnB3RdjQa0Ht4q1ZiRxMYxoDX8zBqwxgJqjplHHu4J91C6uAALRu4iuFSDg",
            "Koramangala", "560034", 12.9352, 77.6245, false, "2024-06-01", 4.9, 12, 6, 100),
        SeedUser("u3", "Dev Thakur", "Dev T.", "dev@helperr.test",
            AV + "AB6AXuB9h2kV_XR2px1yDZl0CnFqit8A_Aujh8XwRtl3N9yRfrgswOhf86qKrbbtuOAJbVkNPaPUsQF2UzdEp9FZy7JWve-9-df31vCdPVv3PFpOUKbHK2CstttdjMP3o17JC_lgAN7w9BgvXjYKSDf0pavu0OAvQILyciTQ_q4cb0SneXsv8jRPmLZToLGfrh6kjURjM-qlMa-GNZaxIRgtqrCcgOe6RtLtEi0j2CQQRhbsHvbXxWvLbZ5hEg",
            "Jayanagar", "560011", 12.9250, 77.5938, true, "2023-11-20", 4.7, 8, 4, 100),
        SeedUser("u7", "Kavya Reddy", "Kavya R.", "kavya@helperr.test",
            AV + "AB6AXuAJsGlOl0KTnZ73DpMWZFfwtemp9IJGiNSbT2c_wsdwjki_7Lx_LmaIyHToC904AEfRjCs5ef-zdQfgLsML05K5X0Mt8df2gDvvWA8yT7UK0Azc9d4QlKt1kl1t1NBp-JVtsGbVNhFkL0fquaA3ly6lDqjwJweexPQVXXceGg2SN1YH_eYJwDpquMUvRL4V72deNDhT1jFny1rGOg3PQ1xNeon_wgLEM3zN90uyI6yXU1RNvGr-lQF7VQ",
            "HSR Layout", "560102", 12.9121, 77.6446, true, "2024-03-10", 4.85, 5, 3, 100),
        SeedUser("u4", "Arjun Mehta", "Arjun M.", "arjun@helperr.test",
            AV + "AB6AXuDxgYJoZvLD7ofqHOfRWUWGCRQMeWnjydBoaCL0inTzOjjeBUz53m9KI9fzUaX667pKubCwZpsDZscqunj-HWglL0Tqzd79D362Br89yokJXmCihzmZK-3OVHXwUQyT9cxbRTlBFiP0GWZAuiOh5LVyRyyTFgffccI-4XMu77w-vfLYKlr4fiW-3QNXo0EEOXwHvdyj6TcpFkqLmF36vMt6FWlWNzck314Hg26ygOcMnz0M-eFNQVaTxw",
            "Indiranagar", "560038", 12.9784, 77.6408, true, "2023-04-01", 4.9, 142, 412, 99,
            true, listOf("EV Chargers", "Panels"), 500, "Master Electrician & Smart Home", "0.8 km", "electrical"),
        SeedUser("u5", "Ananya Iyer", "Ananya I.", "ananya@helperr.test",
            AV + "AB6AXuCVYrAlVEjhcKr0Zxj2BxCubuNUD9E7LkiQyfJ-hMWP6wEgSLvUlTOqymNmTyd-2svgMwJ2RAJwaRA7_Y9Clu3Dfl-nYJAH4V-AZx9xgOL_PKUct4FAl8bk4IVHSsBBm5z7HrclbqV8Xkd5YGxc5CXBpqJEfAFLgp33effS1xfsOZrC7NgIFJwUo0hBwpMUtAwmj7bLfOON_n06z97MkEmwPf76Kof-YYcEqzor5p6H34fAyGhYxrzLMQ",
            "Koramangala", "560034", 12.9340, 77.6250, true, "2023-08-15", 5.0, 89, 234, 100,
            true, listOf("Non-Toxic", "Pet Friendly"), 300, "Eco-Friendly Deep Cleaning & Turnover", "1.2 km", "cleaning"),
        SeedUser("u6", "Rohan Verma", "Rohan V.", "rohan@helperr.test",
            AV + "AB6AXuCeJLDGq3dPvlK4b3LKaOdhukYjFTjhMJ8MEqN16QPknDd7OiDK1oM0lqC7MEtibDGDF2y-f2t8vjIRy_XDOygkrdFNTg1m-erKRq_C0EndAq-JB1YFqavMjH8M21bM16-SpUUuv34YgWALcZQn0_WsbM4B5IyfOJS9vDvY812PYx6lBmGesHMKaFJqRlMewIv_KqitfA6VWnblXII3BzZrLqgIXEBT8FVbdHjltqv2xEVxi0pCgCCzYg",
            "Koramangala", "560034", 12.9360, 77.6230, false, "2022-12-01", 4.9, 210, 380, 98,
            true, listOf("Built-ins", "Decks"), 550, "Custom Woodwork & Cabinet Repair", "2.4 km", "handymen"),
        SeedUser("u8", "Divya Nair", "Divya N.", "divya@helperr.test",
            AV + "AB6AXuBNruNd092vH-j-YMGbammDb8uoxxvJVbZN5JXsvZYfbgc9r_3HAWEXciS6nh7z0Buh8vmsT9mpKDrlxTNFoR5D9ip2v--iAkVvxLo3hgAzrgwJfVZ4vblLRAAM10nu0S4u1m7DTwVohVjnkDa7YV2qclXkaEwfbyCZg-ImDfDBXBryeIXokzbgCy2_RNiXYTdblnl84mBYmt9goVlKdWnVoUmVB8MM8_4_BzzRSgGChSsnldEhTueQwA",
            "Whitefield", "560066", 12.9698, 77.7500, true, "2024-02-20", 5.0, 64, 98, 100,
            true, listOf("Dog Walking", "Garden Care"), 250, "Pet Care & Garden", "0.4 km", "landscaping", true),
        SeedUser("u9", "Karan Malhotra", "Karan M.", "karan@helperr.test",
            AV + "AB6AXuAbHe48cyQNhl0u8TUwJHemXOmniXB7KeJNvhnqPRFomNe_O6xr7tgCa-1XPfJmOFSy6foGxf2xRQ_pfr46DCUjic0pc_Bg7hjoP_d8ADw2sWtzZRsZVKA8B5b972gjf8n74Yg8GshQZUowtnuCOv7XoX0RhN2xvAHTT27BUjBIJKu8pYHYH2YK6E6TvBHAztXgTA8Z1F_7YLNlfwsMEWENG6PZixvdH1BI_J7eF_1lzu1UdjUof7Y5VA",
            "Indiranagar", "560038", 12.9790, 77.6415, true, "2023-09-10", 4.9, 210, 356, 97,
            true, listOf("Custom Carpentry", "Furniture"), 550, "Custom Carpentry", "1.5 km", "handymen"),
    )

    private fun badge(type: String, label: String, icon: String, color: String) =
        Document("type", type).append("label", label).append("icon", icon).append("color", color)

    private data class SeedTask(
        val id: String, val posterId: String, val title: String, val description: String, val category: String,
        val urgency: String, val scheduledDate: String? = null, val hourlyRate: Int, val fixedPrice: Int? = null,
        val estimatedHours: Int, val neighborhood: String, val distance: String, val lat: Double, val lng: Double,
        val badges: List<Document>, val applicantCount: Int = 0, val payLabel: String, val payExtra: String? = null,
        val rateUnit: String? = null, val spotsFilled: Int? = null, val spotsTotal: Int? = null, val actionLabel: String? = null,
    )

    private val TASKS = listOf(
        SeedTask("t1", "u2", "Emergency Kitchen Pipe Leak",
            "P-trap under double sink burst this morning. Valve shutoff in place, replacement PVC and sealing needed ASAP before dinner.",
            "plumbing", "asap", null, 600, 1200, 2, "Koramangala", "0.6 km", 12.9352, 77.6245,
            listOf(badge("urgent", "Urgent Today", "timer", "error")), 3, "Offered Pay", "or ₹1200 flat"),
        SeedTask("t2", "u2", "Mount 65\" OLED TV on Masonry Wall",
            "Sanus tilting bracket already unboxed. Brick wall above fireplace requires hammer drill and masonry anchors. Heavy lifting assistance provided.",
            "handymen", "flexible", null, 450, null, 2, "Koramangala", "1.2 km", 12.9380, 77.6210,
            listOf(badge("category", "Mounting & Installation", "handyman", "primary-container")), 0, "Budget Rate", "est. ~2 hrs (₹900)"),
        SeedTask("t3", "u3", "2-Bedroom Move Downstairs",
            "Moving couch, queen mattress, and 12 pre-packed moving boxes from 2nd floor flat into rental Tempo parked right out front. Dollies on site.",
            "movers", "weekend", "2026-09-14T10:00:00Z", 400, null, 3, "Jayanagar", "2.0 km", 12.9250, 77.5938,
            listOf(badge("info", "2 Helpers Needed", "group", "surface-container-high")), 1, "Rate Per Helper", null,
            "/hr/person", 1, 2, "Apply Spot"),
        SeedTask("t4", "u7", "Native Garden Spring Cleanup & Shrub Pruning",
            "Hedge pruning, pulling weeds along the gravel pathway, and bagging fallen leaves. Yard waste bags and tools provided.",
            "landscaping", "today", null, 300, null, 3, "HSR Layout", "1.8 km", 12.9121, 77.6446,
            listOf(badge("category", "Yard & Garden", "yard", "surface-container-high")), 0, "Offered Pay", "est. ~3 hrs"),
    )

    private data class SeedBid(val id: String, val taskId: String, val helperId: String, val proposedRate: Int, val message: String, val status: String)

    private val BIDS = listOf(
        SeedBid("b1", "t1", "u4", 500, "I have the replacement quarter-turn ball valve and brass washers in my van. Can be there in 20 minutes.", "accepted"),
        SeedBid("b2", "t1", "u5", 450, "Available immediately. Have dealt with similar P-trap issues before.", "pending"),
        SeedBid("b3", "t1", "u6", 550, "Experienced plumber. Can fix this within an hour.", "pending"),
    )

    private val upsert = UpdateOptions().upsert(true)

    suspend fun run(mongo: Mongo) {
        TaskDerivations.CATEGORIES.forEachIndexed { i, c ->
            mongo.categories.updateOne(
                Filters.eq("_id", c.id),
                Updates.combine(Updates.set("label", c.label), Updates.set("icon", c.icon), Updates.set("order", i)),
                upsert,
            )
        }

        val now = Date()
        for (u in USERS) {
            val sets: List<Bson> = listOf(
                Updates.set("name", u.name), Updates.set("shortName", u.shortName), Updates.set("avatar", u.avatar),
                Updates.set("location", Document("neighborhood", u.neighborhood).append("city", "Bengaluru").append("state", "KA")
                    .append("zip", u.zip).append("lat", u.lat).append("lng", u.lng)),
                Updates.set("geo", Store.geoPoint(u.lat, u.lng)),
                Updates.set("isVerified", u.isVerified), Updates.set("rating", u.rating),
                Updates.set("reviewCount", u.reviewCount), Updates.set("completedJobs", u.completedJobs),
                Updates.set("onTimePayRate", u.onTimePayRate), Updates.set("subscriptionActive", u.subscriptionActive),
                Updates.set("skills", u.skills), Updates.set("hourlyRate", u.hourlyRate), Updates.set("bio", u.bio),
                Updates.set("category", u.category), Updates.set("distance", u.distance), Updates.set("available", u.available),
                Updates.setOnInsert("email", u.email), Updates.setOnInsert("authProvider", "seed"),
                Updates.setOnInsert("memberSince", u.memberSince), Updates.setOnInsert("escrowBalance", 0),
                Updates.setOnInsert("savedHelperIds", emptyList<String>()), Updates.setOnInsert("createdAt", now),
            )
            mongo.users.updateOne(Filters.eq("_id", u.id), Updates.combine(sets), upsert)
        }

        for (t in TASKS) {
            val sets: List<Bson> = listOf(
                Updates.set("title", t.title), Updates.set("description", t.description), Updates.set("category", t.category),
                Updates.set("urgency", t.urgency), Updates.set("scheduledDate", t.scheduledDate?.let { Date.from(Instant.parse(it)) }),
                Updates.set("hourlyRate", t.hourlyRate), Updates.set("fixedPrice", t.fixedPrice),
                Updates.set("estimatedHours", t.estimatedHours),
                Updates.set("location", Document("neighborhood", t.neighborhood).append("distance", t.distance).append("lat", t.lat).append("lng", t.lng)),
                Updates.set("badges", t.badges), Updates.set("payLabel", t.payLabel), Updates.set("payExtra", t.payExtra),
                Updates.set("rateUnit", t.rateUnit), Updates.set("spotsFilled", t.spotsFilled), Updates.set("spotsTotal", t.spotsTotal),
                Updates.set("actionLabel", t.actionLabel),
                Updates.setOnInsert("posterId", t.posterId), Updates.setOnInsert("status", "open"),
                Updates.setOnInsert("rateType", "hourly"), Updates.setOnInsert("photos", emptyList<String>()),
                Updates.setOnInsert("applicantCount", t.applicantCount), Updates.setOnInsert("applicantAvatars", emptyList<Document>()),
                Updates.setOnInsert("assignedHelperId", null), Updates.setOnInsert("spotsAccepted", 0),
                Updates.setOnInsert("createdAt", now),
            )
            mongo.tasks.updateOne(Filters.eq("_id", t.id), Updates.combine(sets), upsert)
        }

        for (b in BIDS) {
            mongo.bids.updateOne(
                Filters.and(Filters.eq("taskId", b.taskId), Filters.eq("helperId", b.helperId)),
                Updates.combine(
                    Updates.set("proposedRate", b.proposedRate), Updates.set("message", b.message), Updates.set("status", b.status),
                    Updates.setOnInsert("_id", b.id), Updates.setOnInsert("rateType", "hourly"), Updates.setOnInsert("createdAt", now),
                ),
                upsert,
            )
        }

        mongo.stats.updateOne(
            Filters.eq("_id", "global"),
            Updates.combine(
                Updates.set("avgHourlyRate", 450), Updates.set("avgFirstQuoteMinutes", 4),
                Updates.set("helpersOnline", 14), Updates.set("totalProsNearby", 1400),
                Updates.setOnInsert("tasksThisWeek", 24),
            ),
            upsert,
        )
    }
}

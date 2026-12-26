package com.helperr.server.domain

import com.helperr.server.jsNumberText
import kotlinx.serialization.json.*
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong

data class Category(val id: String, val label: String, val icon: String?)

object TaskDerivations {
    val CATEGORIES = listOf(
        Category("all", "All", null),
        Category("handymen", "Handymen", "handyman"),
        Category("cleaning", "Cleaning", "cleaning_services"),
        Category("movers", "Movers", "local_shipping"),
        Category("plumbing", "Plumbers", "plumbing"),
        Category("electrical", "Electrical", "bolt"),
        Category("landscaping", "Landscaping", "yard"),
        Category("painters", "Painters", "format_paint"),
    )

    private fun badge(type: String, label: String, icon: String?, color: String) = buildJsonObject {
        put("type", type); put("label", label); put("icon", icon); put("color", color)
    }

    fun badges(category: String?, urgency: String?, spotsTotal: Int, categories: List<Category>): JsonArray {
        val list = mutableListOf<JsonElement>()
        when (urgency) {
            "asap" -> list += badge("urgent", "Urgent Today", "timer", "error")
            "today" -> list += badge("urgent", "Today", "bolt", "error")
        }
        val cat = categories.firstOrNull { it.id == category }
        if (cat != null && cat.id != "all") list += badge("category", cat.label, cat.icon, "primary-container")
        if (spotsTotal > 1) list += badge("info", "$spotsTotal Helpers Needed", "group", "surface-container-high")
        return JsonArray(list)
    }

    data class Economics(
        val payLabel: String,
        val payExtra: String?,
        val rateUnit: String?,
        val actionLabel: String,
        val spotsTotal: Int?,
        val spotsFilled: Int?,
    )

    private fun nonZero(d: Double?): Double? = d?.takeIf { it != 0.0 && !it.isNaN() }

    fun economics(rateType: String?, hourlyRate: Double?, fixedPrice: Double?, estimatedHours: Double?, spotsTotal: Int): Economics {
        val isMultiSpot = spotsTotal > 1
        val isFixed = rateType == "fixed"
        val fixed = nonZero(fixedPrice)
        val hourly = nonZero(hourlyRate)
        val hours = nonZero(estimatedHours)

        val payExtra: String? = if (isFixed && fixed != null) {
            val hoursNote = if (hours != null) " • est. ~${jsNumberText(hours)} hrs" else ""
            if (isMultiSpot) "total ₹${jsNumberText(fixed)} for $spotsTotal helpers$hoursNote"
            else hours?.let { "est. ~${jsNumberText(it)} hrs" }
        } else if (rateType == "hourly" && hourly != null && hours != null) {
            val total = if (isMultiSpot) hourly * spotsTotal * hours else hourly * hours
            "est. ~${jsNumberText(hours)} hrs (₹${jsRound(total)})"
        } else null

        return Economics(
            payLabel = if (isFixed && !isMultiSpot) "Fixed Price" else "Offered Pay",
            payExtra = payExtra,
            rateUnit = if (isMultiSpot) (if (isFixed) "/person" else "/hr/person") else null,
            actionLabel = if (isMultiSpot) "Apply Spot" else "Send Offer",
            spotsTotal = if (isMultiSpot) spotsTotal else null,
            spotsFilled = if (isMultiSpot) 0 else null,
        )
    }

    /** JavaScript Math.round semantics (round half up). */
    fun jsRound(d: Double): Long = Math.floor(d + 0.5).toLong()

    private val datePart = DateTimeFormatter.ofPattern("MMM d", Locale.US)
    private val weekdayPart = DateTimeFormatter.ofPattern("EEE", Locale.US)
    private val timePart = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    fun scheduleInfo(urgency: String?, scheduledDate: Instant?, zone: ZoneId): JsonObject {
        fun info(icon: String, label: String) = buildJsonObject { put("icon", icon); put("label", label) }
        return when (urgency) {
            "asap" -> info("bolt", "Urgent")
            "today" -> info("today", "Today")
            "weekend" -> info("event", "This Weekend")
            "scheduled" -> if (scheduledDate != null) {
                val z = scheduledDate.atZone(zone)
                info("event", "${datePart.format(z)}, ${weekdayPart.format(z)} ${timePart.format(z)}")
            } else info("event", "Scheduled")
            else -> info("schedule", "Flexible Time")
        }
    }

    fun postedAgo(createdAt: Instant?, now: Instant = Instant.now()): String {
        if (createdAt == null) return "Just now"
        val minutes = maxOf(0L, Duration.between(createdAt, now).toMinutes())
        if (minutes < 1) return "Just now"
        if (minutes < 60) return "${minutes}m ago"
        val hours = minutes / 60
        if (hours < 24) return "${hours}h ago"
        return "${hours / 24}d ago"
    }

    fun shortName(name: String): String {
        val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return if (parts.size > 1) "${parts.first()} ${parts.last().first()}." else name.trim()
    }

    /** Chat text posted when a helper sends an offer on a task. */
    fun offerMessage(
        rateType: String?,
        proposedRate: Double?,
        spotsTotal: Int?,
        estimatedHours: Double?,
        title: String,
        description: String?,
        note: String?,
    ): String {
        val isMultiSpot = (spotsTotal ?: 0) > 1
        val rateText: String
        var estimate = ""
        if (proposedRate == null) {
            rateText = "an offer"
        } else if (rateType == "fixed") {
            rateText = if (isMultiSpot) "₹${jsNumberText(proposedRate)} flat / person (1 of $spotsTotal spots)"
            else "₹${jsNumberText(proposedRate)} flat for the whole task"
        } else {
            rateText = if (isMultiSpot) "₹${jsNumberText(proposedRate)}/hr/person" else "₹${jsNumberText(proposedRate)}/hr"
            val hrs = nonZero(estimatedHours)
            if (hrs != null) estimate = " • est. ~${jsNumberText(hrs)} hrs = ₹${jsRound(proposedRate * hrs)} for this helper"
        }
        val sb = StringBuilder("Sent an offer of $rateText$estimate for \"$title\"")
        if (!description.isNullOrEmpty()) {
            val snippet = if (description.length > 120) description.take(120) + "…" else description
            sb.append("\n\nTask: ").append(snippet)
        }
        if (!note.isNullOrEmpty()) sb.append("\n\nNote: \"").append(note).append('"')
        return sb.toString()
    }

    fun roundTo2(d: Double): Double = (d * 100).roundToLong() / 100.0
}

package com.helperr.server

import kotlinx.serialization.json.*
import org.bson.Document
import org.bson.types.ObjectId
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Date

val AppJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = true
    encodeDefaults = true
}

private val isoFormatter: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT

fun isoString(date: Date): String = isoFormatter.format(date.toInstant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS))
fun isoString(instant: Instant): String = isoFormatter.format(instant.truncatedTo(java.time.temporal.ChronoUnit.MILLIS))

/** Numbers are emitted like JavaScript does: integral doubles have no ".0". */
fun jsNumber(n: Number?): JsonPrimitive = when (n) {
    null -> JsonNull
    is Int, is Long, is Short, is Byte -> JsonPrimitive(n.toLong())
    else -> {
        val d = n.toDouble()
        if (d.isFinite() && d == Math.rint(d) && kotlin.math.abs(d) < 9.0e15) JsonPrimitive(d.toLong()) else JsonPrimitive(d)
    }
}

fun jsNumberText(n: Number): String = jsNumber(n).content

/** Converts a BSON value read from MongoDB into JSON. */
fun Any?.toJson(): JsonElement = when (this) {
    null -> JsonNull
    is JsonElement -> this
    is String -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    is Number -> jsNumber(this)
    is Date -> JsonPrimitive(isoString(this))
    is Instant -> JsonPrimitive(isoString(this))
    is ObjectId -> JsonPrimitive(this.toHexString())
    is Map<*, *> -> JsonObject(this.entries.associate { (k, v) -> k.toString() to v.toJson() })
    is Iterable<*> -> JsonArray(this.map { it.toJson() })
    is Array<*> -> JsonArray(this.map { it.toJson() })
    else -> JsonPrimitive(this.toString())
}

/** Converts JSON from a request body into a BSON-storable value. */
fun JsonElement?.toBson(): Any? = when (this) {
    null, JsonNull -> null
    is JsonPrimitive -> when {
        isString -> content
        booleanOrNull != null -> boolean
        longOrNull != null -> long
        doubleOrNull != null -> double
        else -> content
    }
    is JsonObject -> Document().also { doc -> this.forEach { (k, v) -> doc[k] = v.toBson() } }
    is JsonArray -> this.map { it.toBson() }
}

// ---- JsonObject accessors (lenient, JS-like) ----

fun JsonObject.has(key: String): Boolean = containsKey(key)
fun JsonObject.isNullOrMissing(key: String): Boolean = this[key] == null || this[key] is JsonNull

fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let {
    if (it.isString) it.content else it.content
}

fun JsonObject.num(key: String): Double? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let {
    it.doubleOrNull ?: it.content.trim().toDoubleOrNull()
}

fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let {
    it.booleanOrNull ?: when (it.content) { "true" -> true; "false" -> false; else -> null }
}

fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray

/** JS truthiness for a JSON value. */
fun JsonElement?.truthy(): Boolean = when (this) {
    null, JsonNull -> false
    is JsonPrimitive -> when {
        isString -> content.isNotEmpty()
        booleanOrNull != null -> boolean
        doubleOrNull != null -> doubleOrNull != 0.0 && !doubleOrNull!!.isNaN()
        else -> true
    }
    else -> true
}

// ---- BSON Document accessors ----

fun Document.str(key: String): String? = when (val v = this[key]) {
    null -> null
    is String -> v
    else -> v.toString()
}

fun Document.dbl(key: String): Double? = (this[key] as? Number)?.toDouble()
fun Document.int(key: String): Int? = (this[key] as? Number)?.toInt()
fun Document.boolOrNull(key: String): Boolean? = this[key] as? Boolean
fun Document.doc(key: String): Document? = this[key] as? Document
fun Document.date(key: String): Date? = this[key] as? Date

@Suppress("UNCHECKED_CAST")
fun Document.strList(key: String): List<String> = (this[key] as? List<Any?>)?.mapNotNull { it?.toString() } ?: emptyList()

fun Document.id(): String = this["_id"].toString()

fun newId(): String = ObjectId().toHexString()

fun buildJson(block: JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject(block)

fun JsonObjectBuilder.putNum(key: String, n: Number?) = put(key, jsNumber(n))

fun JsonObject.plus(vararg pairs: Pair<String, JsonElement>): JsonObject = JsonObject(this.toMutableMap().apply { pairs.forEach { (k, v) -> this[k] = v } })

fun errorJson(message: String): JsonObject = buildJsonObject { put("error", message) }

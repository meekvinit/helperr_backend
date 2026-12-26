package com.helperr.server.domain

import kotlin.math.*

data class LatLng(val lat: Double, val lng: Double)

object Geo {
    private const val EARTH_RADIUS_KM = 6371.0
    val BENGALURU_CENTER = LatLng(12.9716, 77.5946)

    private val centroids = mapOf(
        "koramangala" to LatLng(12.9352, 77.6245),
        "jayanagar" to LatLng(12.9250, 77.5938),
        "hsr layout" to LatLng(12.9121, 77.6446),
        "indiranagar" to LatLng(12.9784, 77.6408),
        "whitefield" to LatLng(12.9698, 77.7500),
    )

    fun haversineKm(a: LatLng, b: LatLng): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLng / 2).pow(2)
        return 2 * EARTH_RADIUS_KM * asin(min(1.0, sqrt(h)))
    }

    fun formatDistanceLabel(km: Double): String = when {
        km < 1 -> "${(km * 1000).roundToLong()} m away"
        km < 10 -> "${String.format(java.util.Locale.US, "%.1f", km)} km away"
        else -> "${km.roundToLong()} km away"
    }

    fun centroidFor(neighborhood: String?): LatLng? {
        val key = neighborhood?.trim()?.lowercase() ?: return null
        centroids[key]?.let { return it }
        // Allow labels like "Koramangala 560034"
        return centroids.entries.firstOrNull { key.startsWith(it.key) }?.value
    }

    fun resolveCoordinates(lat: Double?, lng: Double?, neighborhood: String?): LatLng {
        if (lat != null && lng != null && lat.isFinite() && lng.isFinite()) return LatLng(lat, lng)
        return centroidFor(neighborhood) ?: BENGALURU_CENTER
    }

    fun round1(km: Double): Double = (km * 10).roundToLong() / 10.0
}

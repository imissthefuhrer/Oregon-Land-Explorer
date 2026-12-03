package org.oregonlandexplorer

import org.maplibre.geojson.Feature
import org.maplibre.geojson.Geometry
import org.maplibre.geojson.MultiPolygon
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sin

internal fun Feature.assessorAcres() = field("ACRES")?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }

private const val WGS84_AXIS = 6378137.0
private const val WGS84_ECCENTRICITY = 0.08181919084262149
private const val SQUARE_METRES_PER_ACRE = 4046.8564224

// Integrate in a WGS84 cylindrical equal-area plane. Assessors supply short
// segments in longitude/latitude, so the result is an estimate from the map.
internal fun calculatedAcres(geometry: Geometry?): Double? {
    fun northing(latitude: Double): Double {
        val s = sin(Math.toRadians(latitude))
        val e = WGS84_ECCENTRICITY
        val es = e * s
        return (1 - e * e) * (s / (1 - es * es) - ln((1 - es) / (1 + es)) / (2 * e))
    }
    fun ring(points: List<Point>): Double {
        if (points.size < 4) return 0.0
        var previous = points.last()
        var q = northing(previous.latitude())
        var area = 0.0
        for (point in points) {
            val next = northing(point.latitude())
            val delta = (point.longitude() - previous.longitude() + 540) % 360 - 180
            area += Math.toRadians(delta) * (q + next)
            q = next
            previous = point
        }
        return abs(area) * WGS84_AXIS * WGS84_AXIS / 4
    }
    fun polygon(rings: List<List<Point>>): Double =
        (rings.firstOrNull()?.let(::ring) ?: 0.0) - rings.drop(1).sumOf(::ring)

    val squareMetres = when (geometry) {
        is Polygon -> polygon(geometry.coordinates())
        is MultiPolygon -> geometry.coordinates().sumOf(::polygon)
        else -> return null
    }
    return (squareMetres / SQUARE_METRES_PER_ACRE).takeIf { it.isFinite() && it > 0 }
}

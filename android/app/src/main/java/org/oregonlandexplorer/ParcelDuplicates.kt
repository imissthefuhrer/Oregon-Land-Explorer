package org.oregonlandexplorer

import android.graphics.Path
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.geojson.Feature
import org.maplibre.geojson.MultiPolygon
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import java.time.Instant
import java.util.Locale

internal data class ParcelRecord(val pack: MapPackage, val feature: Feature) {
    val key = requireNotNull(feature.field("parcel_key"))
    val county = key.substringBefore(':')
    val lot = identifier("TAXLOT")
    val account = identifier("TAXACCT")
    private fun identifier(field: String) = feature.field(field)?.uppercase(Locale.ROOT)
        ?.takeUnless { it in setOf("0", "NULL", "NA", "N/A", "UNKNOWN", "NONE") }
}

internal object ParcelDuplicates {
    val sourceOrder = compareByDescending<MapPackage> {
        val manifest = it.manifest
        runCatching { Instant.parse(manifest.optString("source_updated_at")) }.getOrElse {
            Instant.parse(manifest.getString("extracted_at"))
        }
    }.thenByDescending { it.manifest.optString("source_namespace") == "marion-open" }.thenBy { it.id }

    private fun equivalent(a: ParcelRecord, b: ParcelRecord): Boolean {
        if (a.county != b.county || a.lot == null || a.lot != b.lot) return false
        if (a.account != null && b.account != null && a.account != b.account) return false
        val aSource = a.pack.manifest.optString("parcel_source")
        val bSource = b.pack.manifest.optString("parcel_source")
        if (aSource.isBlank() || bSource.isBlank()) return false
        // Same-publisher rows with different IDs may be separate interests in one lot.
        if (aSource == bSource && (a.account == null || b.account == null)) return false
        return similarBoundary(a.feature, b.feature)
    }

    fun groups(records: List<ParcelRecord>): List<List<ParcelRecord>> {
        val groups = mutableListOf<MutableList<ParcelRecord>>()
        for (record in records.sortedWith(compareBy(sourceOrder) { it.pack })) {
            val group = groups.firstOrNull { candidates -> candidates.all { equivalent(it, record) } }
            if (group == null) groups.add(mutableListOf(record)) else group.add(record)
        }
        return groups
    }

    fun retainAttributes(preferred: Feature, older: List<ParcelRecord>) {
        if (preferred.assessorAcres() == null) {
            older.firstNotNullOfOrNull { it.feature.assessorAcres() }?.let {
                preferred.addNumberProperty("ACRES", it)
            }
        }
        // Keep the older name as historical evidence and preserve the current owner lookup status.
        if (preferred.field("OWNERNAME") == null && preferred.field("REPORTED_OWNERNAME") == null &&
            preferred.field("owner_match_status") in listOf(null, "not_installed")) {
            val previous = older.firstOrNull { it.feature.field("OWNERNAME") != null ||
                it.feature.field("REPORTED_OWNERNAME") != null }
            previous?.let {
                preferred.addStringProperty("REPORTED_OWNERNAME", it.feature.field("OWNERNAME")
                    ?: it.feature.field("REPORTED_OWNERNAME"))
                val manifest = it.pack.manifest
                preferred.addStringProperty("historical_owner_source",
                    "${manifest.getString("name")} · retrieved ${manifest.getString("extracted_at")}\n${manifest.optString("parcel_source")}")
            }
        }
        if (older.isNotEmpty()) preferred.addStringProperty("duplicate_boundaries", JSONObject().apply {
            for ((layerSuffix, records) in older.groupBy { if (it.pack.tiled) "-${it.pack.id}" else "" }) {
                put(layerSuffix, JSONArray(records.map { it.key }))
            }
        }.toString())
    }

    fun renderExclusions(feature: Feature): Map<String, Set<String>> {
        val groups = JSONObject(feature.field("duplicate_boundaries") ?: return emptyMap())
        return groups.keys().asSequence().associateWith { suffix ->
            val keys = groups.getJSONArray(suffix)
            (0 until keys.length()).map { keys.getString(it) }.toSet()
        }
    }

    private fun polygons(feature: Feature): List<List<List<Point>>> = when (val geometry = feature.geometry()) {
        is Polygon -> listOf(geometry.coordinates())
        is MultiPolygon -> geometry.coordinates()
        else -> emptyList()
    }

    private fun similarBoundary(a: Feature, b: Feature): Boolean {
        if (a.geometry() == b.geometry()) return true
        val first = polygons(a)
        val second = polygons(b)
        var west = Double.POSITIVE_INFINITY
        var south = Double.POSITIVE_INFINITY
        var east = Double.NEGATIVE_INFINITY
        var north = Double.NEGATIVE_INFINITY
        for (polygon in first + second) for (ring in polygon) for (point in ring) {
            west = minOf(west, point.longitude())
            south = minOf(south, point.latitude())
            east = maxOf(east, point.longitude())
            north = maxOf(north, point.latitude())
        }
        if (east <= west || north <= south) return false
        // Compare filled footprints in a common grid, including holes and multipart parcels.
        // Scaling each axis preserves area ratios and keeps the pixel budget fixed.
        val size = 512
        val clip = Region(0, 0, size, size)
        fun footprint(polygons: List<List<List<Point>>>): Region {
            val result = Region()
            for (polygon in polygons) {
                val path = Path().apply { fillType = Path.FillType.EVEN_ODD }
                for (ring in polygon) {
                    for ((index, point) in ring.withIndex()) {
                        val x = ((point.longitude() - west) / (east - west) * size).toFloat()
                        val y = ((point.latitude() - south) / (north - south) * size).toFloat()
                        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    path.close()
                }
                result.op(Region().apply { setPath(path, clip) }, Region.Op.UNION)
            }
            return result
        }
        fun area(region: Region): Int {
            val iterator = RegionIterator(region)
            val rect = Rect()
            var total = 0
            while (iterator.next(rect)) total += rect.width() * rect.height()
            return total
        }
        val left = footprint(first)
        val right = footprint(second)
        val difference = area(Region(left).apply { op(right, Region.Op.XOR) })
        val union = area(left.apply { op(right, Region.Op.UNION) })
        return union > 0 && difference * 20 <= union
    }
}

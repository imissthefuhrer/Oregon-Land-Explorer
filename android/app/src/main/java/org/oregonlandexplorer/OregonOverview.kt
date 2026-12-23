package org.oregonlandexplorer

import android.content.Context
import android.util.AtomicFile
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.geometry.LatLngBounds

internal class OregonOverview(context: Context) {
    private val tiles: LocalTiles.Archive
    private val template = context.assets.open("oregon-overview-style.json").bufferedReader().use { it.readText() }

    init {
        // Keep the immutable, versioned asset outside the imported package registry.
        val archive = File(context.filesDir, "oregon-overview-v1/overview.pmtiles")
        synchronized(copyLock) {
            val atomic = AtomicFile(archive)
            if (!archive.isFile) {
                context.assets.open("overview/overview.pmtiles").use { input ->
                    val output = atomic.startWrite()
                    try {
                        input.copyTo(output)
                        atomic.finishWrite(output)
                    } catch (failure: Exception) {
                        atomic.failWrite(output)
                        throw failure
                    }
                }
            }
        }
        tiles = LocalTiles.register(archive)
    }

    fun style(packages: List<MapPackage>): JSONObject {
        val installed = packages.filter { it.kind == "parcels" || it.kind == "legacy" }
            .mapNotNull { pack ->
                val county = pack.manifest.optString("county")
                when {
                    OregonCounty.name(county) != null -> county
                    pack.manifest.optString("source_namespace") in setOf("marion-open", "marion-county-owner") -> "41047"
                    pack.id == "gervais-original-parcels" -> "41047"
                    else -> null
                }
            }.toSortedSet()
        return JSONObject(template).apply {
            getJSONObject("sources").put("oregon-overview", LocalTiles.source(tiles, "vector"))
            if (installed.isNotEmpty()) getJSONArray("layers").getJSONObject(0).getJSONObject("paint").put(
                "fill-color", JSONArray().put("match").put(JSONArray().put("get").put("fips"))
                    .put(JSONArray(installed.toList())).put(COVERED_COLOR).put(UNINSTALLED_COLOR)
            )
        }
    }

    companion object {
        private val copyLock = Any()
        const val COVERED_COLOR = "#c7b7d8"
        const val UNINSTALLED_COLOR = "#eee9db"
        const val REGIONAL_ZOOM = 9.0
        val bounds: LatLngBounds = LatLngBounds.from(46.31, -116.45, 41.98, -124.58)

        fun contains(latitude: Double, longitude: Double): Boolean =
            latitude in bounds.latitudeSouth..bounds.latitudeNorth &&
                longitude in bounds.longitudeWest..bounds.longitudeEast
    }
}

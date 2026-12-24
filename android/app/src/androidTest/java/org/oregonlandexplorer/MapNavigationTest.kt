package org.oregonlandexplorer

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.RectF
import android.location.Location
import android.location.LocationManager
import android.os.Debug
import android.os.SystemClock
import android.view.View
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.File
import kotlin.math.abs
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView

class MapNavigationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Test fun fitOregonCoastParcelsAndGpsOffline() {
        assertTrue(context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode >= 14L)
        assertEquals("1", device.executeShellCommand("settings get global airplane_mode_on").trim())
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.INTERNET))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await(scenario, "Renderer ready") { it.ready && it.mapReadyMs > 0 }
            lateinit var region: Region
            scenario.onActivity { activity ->
                region = activity.region!!
                assertTrue("Use the portrait emulator", activity.mapView.height > activity.mapView.width)
            }
            val coastalDetail = region.packages.any { it.id == "north-coast-outdoors" && it.enabled }
            val parcel = region.parcelPackages.asSequence().mapNotNull { pack ->
                pack.manifest.optJSONObject("selection_test")?.let {
                    LatLng(it.getDouble("latitude"), it.getDouble("longitude"))
                }
            }.first { point -> region.select(point.latitude, point.longitude).size == 1 }
            if (coastalDetail) {
                assertEquals(setOf("41005", "41007", "41041", "41047", "41057"),
                    region.parcelPackages.map { it.manifest.optString("county") }.filter { it.isNotEmpty() }.toSet())
                assertEquals(115870, region.ownerPackages.single().manifest.getInt("owner_count"))
                assertEquals(6, region.publicLandPackages.size)
            }

            fit(scenario)
            await(scenario, "Statewide cities, highways, rivers and county names") { activity ->
                val map = activity.map!!
                val screen = RectF(0f, 0f, activity.mapView.width.toFloat(), activity.mapView.height.toFloat())
                listOf("oregon-city-labels", "oregon-highways", "oregon-rivers", "oregon-counties-labels")
                    .all { map.queryRenderedFeatures(screen, it).isNotEmpty() }
            }
            scenario.onActivity {
                val map = it.map!!
                val bounds = map.projection.visibleRegion.latLngBounds
                assertTrue(bounds.contains(oregonNorthwest))
                assertTrue(bounds.contains(oregonSoutheast))
                assertTrue(map.queryRenderedFeatures(map.projection.toScreenLocation(LatLng(44.05, -121.30)),
                    "oregon-county-coverage").isNotEmpty())
                assertTrue(map.queryRenderedFeatures(map.projection.toScreenLocation(parcel),
                    *it.region!!.parcelLayerIds.toTypedArray()).isEmpty())
            }

            val sites = listOf(
                Triple("Lincoln City", LatLng(44.974, -124.040), LatLng(44.974, -124.008)),
                Triple("Bayocean", LatLng(45.526, -124.005), LatLng(45.506704, -123.943551)),
                Triple("Tillamook Bay coast", LatLng(45.559, -124.005), LatLng(45.457, -123.890)),
                Triple("Fort Stevens", LatLng(46.180, -124.037), LatLng(46.176, -123.969))
            )
            for ((name, wet, dry) in sites) {
                move(scenario, wet, 15.0)
                await(scenario, "$name ocean geometry") { it.map!!.renders(wet, "pacific-ocean") }
                var rendered = false
                val listener = MapView.OnDidFinishRenderingFrameListener { _, _, _ -> rendered = true }
                scenario.onActivity {
                    it.mapView.addOnDidFinishRenderingFrameListener(listener)
                    it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(dry, 15.0))
                }
                await(scenario, "$name land frame") { rendered }
                scenario.onActivity { it.mapView.removeOnDidFinishRenderingFrameListener(listener) }
                // Regional tiles can take another frame to replace the previous
                // viewport when the app retains all five installed counties.
                await(scenario, "$name land site was painted as ocean") {
                    val map = it.map!!
                    map.cameraPosition.target?.distanceTo(dry)?.let { distance -> distance < 2 } == true &&
                        !map.renders(dry, "pacific-ocean")
                }
            }
            for ((name, water) in listOf(
                "Devils Lake" to LatLng(44.9824, -123.9921),
                "Tillamook Bay" to LatLng(45.546, -123.930)
            )) {
                move(scenario, water, if (coastalDetail) 14.0 else 9.0)
                await(scenario, "$name water polygon") { activity ->
                    val map = activity.map!!
                    val regionalLayers = map.style!!.layers.map { it.id }.filter { it == "water" || it.startsWith("water-") && !it.startsWith("water-labels") }
                    map.renders(water, "pacific-ocean", "oregon-water", *regionalLayers.toTypedArray())
                }
            }

            move(scenario, parcel, 10.0)
            scenario.onActivity { assertTrue(it.selectParcel(parcel)) }
            await(scenario, "Exact parcel selected at inspection zoom") { it.map!!.renders(parcel, "selected-point") }
            fit(scenario)

            val samples = JSONArray()
            repeat(12) { cycle ->
                move(scenario, parcel, 17.0)
                await(scenario, "Regional parcel boundary") { it.map!!.renders(parcel, *it.region!!.parcelLayerIds.toTypedArray()) }
                fit(scenario)
                if (cycle % 3 == 2) samples.put(Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss)
            }
            assertTrue("PSS growth across repeated navigation exceeded 64 MiB: $samples",
                samples.getInt(samples.length() - 1) - samples.getInt(0) < 64 * 1024)
            File(context.filesDir, "overview-pss-kib.json").writeText(samples.toString())

            scenario.onActivity { activity ->
                activity.onLocationChanged(Location(LocationManager.GPS_PROVIDER).apply {
                    latitude = parcel.latitude
                    longitude = parcel.longitude
                    accuracy = 6f
                    elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                })
            }
            await(scenario, "GPS dot at statewide zoom") { it.map!!.renders(parcel, "gps-dot") }
            clickControl(scenario, "GPS")
            await(scenario, "GPS recenters from Oregon to the parcel") {
                val camera = it.map!!.cameraPosition
                val target = camera.target ?: return@await false
                camera.zoom > 16.9 && abs(target.latitude - parcel.latitude) < 0.0001 &&
                    abs(target.longitude - parcel.longitude) < 0.0001
            }
            assertNull(LocalTiles.lastError)
        }
    }

    private fun MapLibreMap.renders(point: LatLng, vararg layers: String): Boolean =
        queryRenderedFeatures(projection.toScreenLocation(point), *layers).isNotEmpty()

    private fun move(scenario: ActivityScenario<MainActivity>, point: LatLng, zoom: Double) {
        scenario.onActivity { it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(point, zoom)) }
    }

    private val oregonNorthwest = LatLng(OregonOverview.bounds.latitudeNorth, OregonOverview.bounds.longitudeWest)
    private val oregonSoutheast = LatLng(OregonOverview.bounds.latitudeSouth, OregonOverview.bounds.longitudeEast)

    private fun fit(scenario: ActivityScenario<MainActivity>) {
        clickControl(scenario, "Fit Oregon")
        await(scenario, "Statewide zoom and county geometry") {
            val map = it.map!!
            val bounds = map.projection.visibleRegion.latLngBounds
            map.cameraPosition.zoom < 6.0 && bounds.contains(oregonNorthwest) && bounds.contains(oregonSoutheast) &&
                map.renders(LatLng(44.05, -121.30), "oregon-county-coverage")
        }
    }

    private fun clickControl(scenario: ActivityScenario<MainActivity>, label: String) {
        scenario.onActivity { activity ->
            val matches = ArrayList<View>()
            activity.window.decorView.findViewsWithText(matches, label, View.FIND_VIEWS_WITH_TEXT)
            val button = matches.filterIsInstance<Button>().singleOrNull { it.text.toString() == label && it.isShown }
            assertNotNull("$label control", button)
            assertTrue("$label click", button!!.performClick())
        }
    }

    private fun await(scenario: ActivityScenario<MainActivity>, message: String, check: (MainActivity) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20000
        while (SystemClock.elapsedRealtime() < deadline) {
            var passed = false
            scenario.onActivity { passed = check(it) }
            if (passed) return
            Thread.sleep(125)
        }
        fail(message)
    }
}

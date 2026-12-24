package org.oregonlandexplorer

import android.os.Debug
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onData
import androidx.test.espresso.action.ViewActions.click
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.File
import org.hamcrest.Matchers
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon

class FieldUsabilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val input = File(context.filesDir, "acceptance")
    private val store = PackageStore(context)

    private fun versions() = JSONArray(store.installed().sortedBy { it.id }.map {
        "${it.id}:${it.enabled}:${PackageStore.sha(File(it.directory, "manifest.json"))}"
    }).toString()

    @Test fun installBaseline() {
        assertEquals(11L, context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode)
        store.installBundled()
        for ((file, count) in listOf(
            "Marion-County-Offline-v0.6.0.zip" to 18, "Clackamas-and-Oregon-Public-Lands.zip" to 8,
            "Lincoln-County-Offline.zip" to 2, "Tillamook-County-Offline.zip" to 2, "Clatsop-County-Offline.zip" to 2
        )) {
            val archive = input.resolve(file)
            archive.inputStream().use { assertEquals(file, count, store.importDownload(it)) }
            assertTrue(archive.delete())
        }
        store.enableCountyMaps()
        input.resolve("installed-before.json").writeText(versions())
    }

    private fun pss(): Int = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss

    @Test fun exploreFiveCountiesOffline() {
        assertEquals(12L, context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode)
        assertEquals("1", device.executeShellCommand("settings get global airplane_mode_on").trim())
        assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(android.Manifest.permission.INTERNET))
        assertEquals(input.resolve("installed-before.json").readText(), versions())
        val region = Region(context)
        assertEquals(setOf("41005", "41007", "41041", "41047", "41057"),
            region.parcelPackages.mapNotNull { it.manifest.optString("county").takeIf { code -> code.length == 5 } }.toSet())
        assertEquals(115870, region.ownerPackages.single().manifest.getInt("owner_count"))
        assertEquals(6, region.publicLandPackages.size)
        val marina = context.assets.open("county-catalog.json").bufferedReader().use {
            JSONObject(it.readText()).getJSONArray("selection_targets").getJSONObject(0)
        }
        val marion = LatLng(marina.getDouble("latitude"), marina.getDouble("longitude"))
        val bayocean = LatLng(45.526, -123.955)
        val accessPoint = LatLng(45.506704, -123.943551)
        val fort = LatLng(46.1815, -123.967)
        val forest = LatLng(45.5862, -123.56036)
        val clackamas = LatLng(45.35298091333535, -122.60688567318067)
        val history = region.select(bayocean.latitude, bayocean.longitude).single()
        assertEquals("41057:tillamook-parcels:3004", history.field("parcel_key"))
        assertNull(history.assessorAcres())
        assertNotNull(history.field("REPORTED_OWNERNAME"))
        assertTrue(region.publicLandAt(bayocean.latitude, bayocean.longitude).isEmpty())
        val acres = calculatedAcres(history.geometry())!!
        assertTrue("Bayocean parcel needs substantial estimated acreage", acres > 30)
        val exterior = listOf(Point.fromLngLat(-123.0,45.0), Point.fromLngLat(-122.99,45.0),
            Point.fromLngLat(-122.99,45.01), Point.fromLngLat(-123.0,45.01), Point.fromLngLat(-123.0,45.0))
        val hollow = listOf(Point.fromLngLat(-122.998,45.002), Point.fromLngLat(-122.992,45.002),
            Point.fromLngLat(-122.992,45.008), Point.fromLngLat(-122.998,45.008), Point.fromLngLat(-122.998,45.002))
        val area = calculatedAcres(Polygon.fromLngLats(listOf(exterior)))!!
        assertEquals(216.53, area, .4)
        assertEquals(.64, calculatedAcres(Polygon.fromLngLats(listOf(exterior,hollow)))!! / area, .003)
        val tests = listOf(
            Triple("Bayocean parcel", bayocean, "41057:tillamook-parcels:3004"),
            Triple("Bayocean access", accessPoint, "41057:tillamook-parcels:9328"),
            Triple("Fort Stevens", fort, "41007:clatsop-parcels:10584793"),
            Triple("Tillamook State Forest", forest, "41057:tillamook-parcels:1072"),
            Triple("Marion", marion, marina.getString("parcel_key")),
            Triple("Clackamas", clackamas, "41005:clackamas-parcels:14346")
        )
        val samples = JSONArray()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val deadline = SystemClock.elapsedRealtime() + 120000
            var ready = false
            while (!ready && SystemClock.elapsedRealtime() < deadline) {
                scenario.onActivity { ready = it.ready && it.mapReadyMs > 0 }
                if (!ready) Thread.sleep(150)
            }
            assertTrue("Renderer did not start", ready)
            fun find(part: String): Boolean {
                repeat(6) {
                    if (device.hasObject(By.textContains(part))) return true
                    device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, .7f)
                    if (device.wait(Until.hasObject(By.textContains(part)), 300)) return true
                }
                return false
            }
            for ((label, point, key) in tests) {
                val hits = region.select(point.latitude, point.longitude)
                val chosen = hits.indexOfFirst { it.field("parcel_key") == key }
                assertTrue("Missing exact parcel for $label", chosen >= 0)
                for (zoom in listOf(10.0, 12.0, 14.0)) {
                    scenario.onActivity { it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(point, zoom)) }
                    Thread.sleep(1700)
                    scenario.onActivity { assertTrue(it.selectParcel(point)) }
                    if (hits.size > 1) {
                        assertTrue(device.wait(Until.hasObject(By.text("Overlapping parcels")), 10000))
                        onData(Matchers.anything()).atPosition(chosen).perform(click())
                    }
                    if (!device.wait(Until.hasObject(By.text("Property details")), 18000)) {
                        device.dumpWindowHierarchy(input.resolve("failed-selection.xml"))
                        device.takeScreenshot(input.resolve("failed-selection.png"))
                        var lookup = 0L
                        scenario.onActivity { lookup = it.lastSelectionMs }
                        fail("$label failed at zoom $zoom (last completed lookup: $lookup ms)")
                    }
                    var lookup = 0L
                    scenario.onActivity { lookup = it.lastSelectionMs }
                    if (zoom == 12.0) {
                        when (label) {
                            "Bayocean parcel" -> {
                                assertTrue(find("Last reported owner:"))
                                assertTrue(find("Bayocean Peninsula"))
                                assertTrue(find("No camping"))
                                assertTrue(find("(calculated)"))
                            }
                            "Bayocean access" -> assertTrue(find("at the county access point"))
                            "Fort Stevens" -> assertTrue(find("Fort Stevens State Park"))
                            "Tillamook State Forest" -> assertTrue(find("Seasonal road restrictions"))
                            "Marion" -> assertTrue("Real Marion owner row missing",
                                find("Assessor owner: ${hits[chosen].field("OWNERNAME")}"))
                        }
                    }
                    // The 114-acre Bayocean parcel must still render its polygon at field zoom.
                    // Tiny lots can collapse at overview scale, where the exact tap stays marked.
                    val highlightLayer = if (label == "Bayocean parcel" && zoom == 12.0) "selected-fill" else "selected-point"
                    var highlighted = false
                    repeat(25) {
                        if (!highlighted) {
                            scenario.onActivity {
                                val map = it.map!!
                                highlighted = map.queryRenderedFeatures(map.projection.toScreenLocation(point), highlightLayer).isNotEmpty()
                            }
                            if (!highlighted) Thread.sleep(120)
                        }
                    }
                    assertTrue("Yellow highlight missing at $label zoom $zoom", highlighted)
                    samples.put(JSONObject().put("site", label).put("zoom", zoom).put("lookup_ms", lookup).put("pss_kib", pss()))
                    device.pressBack()
                    assertTrue(device.wait(Until.gone(By.desc("Close property details")), 5000))
                }
            }
            // At the park level, disable parcel outlines to select its exact agency boundary.
            androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText("Parcels")).perform(click())
            scenario.onActivity { it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(fort, 9.0)) }
            Thread.sleep(1700)
            scenario.onActivity { assertTrue(it.selectParcel(fort)) }
            assertTrue(device.wait(Until.hasObject(By.text("Public-land records")), 10000))
            assertTrue(find("Generally open for recreation"))
        }
        input.resolve("field-v091-report.json").writeText(JSONObject().put("result", "PASS")
            .put("bayocean_calculated_acres", acres).put("samples", samples)
            .put("settled_pss_kib", pss()).put("marion_owner_records", 115870).toString())
    }
}

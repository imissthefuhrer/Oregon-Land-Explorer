package org.oregonlandexplorer

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.json.JSONArray
import org.maplibre.geojson.Feature
import org.junit.Assert.*
import org.junit.Test
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import java.io.File

class OregonExpansionTest {
    @Test fun importMarionBeforeUpgrade() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = PackageStore(context)
        store.installBundled()
        File(context.filesDir, "acceptance/Marion-County-Offline-v0.6.0.zip").inputStream().use {
            assertEquals(18,store.importDownload(it))
        }
        store.enableCountyMaps()
        val records = Region(context).select(45.108,-122.897)
        val verified = records.firstOrNull { it.getProperty("OWNERNAME")?.asString?.isNotBlank()==true }
        assertNotNull("Marion selection needs a previously verified real owner",verified)
        File(context.filesDir,"acceptance/marion-reference.json").writeText(verified!!.toJson())
    }

    @Test fun installAndExploreOffline() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val input = File(context.filesDir,"acceptance")
        val store = PackageStore(context)
        val device = UiDevice.getInstance(instrumentation)
        assertEquals("1",device.executeShellCommand("settings get global airplane_mode_on").trim())
        input.resolve("Clackamas-County.zip").inputStream().use { assertEquals(2,store.importDownload(it)) }
        val layerFiles = input.listFiles()!!.filter { it.name.endsWith(".olepack") }.sortedBy { it.name }
        assertEquals(6,layerFiles.size)
        for(file in layerFiles) file.inputStream().use { store.importPackage(it) }
        val region = Region(context)
        val reference = Feature.fromJson(input.resolve("marion-reference.json").readText())
        assertTrue("Marion owner or geometry changed after upgrade",region.select(45.108,-122.897).any {
            it.getStringProperty("parcel_key")==reference.getStringProperty("parcel_key") &&
                it.getStringProperty("OWNERNAME")==reference.getStringProperty("OWNERNAME") &&
                it.geometry()?.toJson()==reference.geometry()?.toJson()
        })
        val cases = JSONArray(input.resolve("acceptance-points.json").readText())
        for(i in 0 until cases.length()) {
            val point = cases.getJSONObject(i)
            val id = point.getString("package")
            val lat = point.getDouble("lat")
            val lon = point.getDouble("lon")
            val pack = region.packages.single { it.id==id }
            val hits = ParcelDatabase.hits(pack,lat,lon)
            if(point.optBoolean("absent")) {
                assertTrue("USFS ownership shaded a source gap",hits.isEmpty())
            } else {
                assertTrue(point.getString("label"),hits.any { it.getNumberProperty("OBJECTID").toLong()==point.getLong("object_id") })
                if(id=="clackamas-parcels") {
                    val selected = region.select(lat,lon)
                    assertTrue(selected.isNotEmpty())
                    assertTrue(selected.all { it.getProperty("OWNERNAME")?.isJsonNull != false })
                } else {
                    assertTrue(region.publicLandAt(lat,lon).any { it.contains(point.getString("agency")) })
                }
            }
        }
        store.setEnabled("oregon-parks",false)
        assertFalse(Region(context).publicLandPackages.any { it.id=="oregon-parks" })
        store.setEnabled("oregon-parks",true)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var ready = false
            val deadline = SystemClock.elapsedRealtime()+120000
            while(!ready && SystemClock.elapsedRealtime()<deadline) {
                scenario.onActivity { ready = it.ready }
                Thread.sleep(100)
            }
            assertTrue("Offline map startup",ready)
            repeat(120) { index ->
                val point = cases.getJSONObject(index % cases.length())
                scenario.onActivity { activity ->
                    activity.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(
                        LatLng(point.getDouble("lat"),point.getDouble("lon")),14.0+(index%3)))
                }
                Thread.sleep(100)
            }
            Thread.sleep(3000)
            assertNull(LocalTiles.lastError)
            assertTrue(LocalTiles.cacheBytes()<=8*1024*1024)
        }
    }
}

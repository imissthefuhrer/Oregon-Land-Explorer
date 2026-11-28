package org.oregonlandexplorer

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import java.io.File

class OregonExpansionTest {
    private fun marionSnapshot(region: Region, targets: JSONArray): JSONObject {
        val parcelPacks = region.parcelPackages.filter { it.manifest.optString("source_namespace") == "marion-open" }
        assertEquals(16, parcelPacks.size)
        assertEquals(115870, parcelPacks.sumOf { it.manifest.getInt("parcel_count") })
        val ownerPack = region.ownerPackages.single { it.id == "marion-private-owners" }
        assertEquals(115870, ownerPack.manifest.getInt("owner_count"))
        val selections = JSONArray()
        for (i in 0 until targets.length()) {
            val target = targets.getJSONObject(i)
            val feature = region.select(target.getDouble("latitude"), target.getDouble("longitude"))
                .singleOrNull { it.getStringProperty("parcel_key") == target.getString("parcel_key") }
            val name = feature?.getProperty("OWNERNAME")?.takeUnless { it.isJsonNull }?.asString
            assertTrue("Missing verified Marion owner at ${target.getString("name")}",
                !name.isNullOrBlank() && !name.startsWith("SYNTHETIC TEST ONLY"))
            selections.put(JSONObject().put("owner", name).put("geometry", feature!!.geometry()!!.toJson()))
        }
        val packageHashes = JSONArray()
        for (pack in parcelPacks.sortedBy { it.id }) {
            packageHashes.put(PackageStore.sha(pack.parcelFile))
        }
        return JSONObject()
            .put("owner_database", PackageStore.sha(File(ownerPack.directory, "owners.sqlite")))
            .put("parcel_databases", packageHashes)
            .put("selections", selections)
    }

    private fun marionTargets(): JSONArray {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return context.assets.open("county-catalog.json").bufferedReader().use {
            JSONObject(it.readText()).getJSONArray("selection_targets")
        }.also { assertEquals(7, it.length()) }
    }

    @Test fun importMarionBeforeUpgrade() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = PackageStore(context)
        store.installBundled()
        File(context.filesDir, "acceptance/Marion-County-Offline-v0.6.0.zip").inputStream().use {
            assertEquals(18,store.importDownload(it))
        }
        store.enableCountyMaps()
        File(context.filesDir,"acceptance/marion-reference.json")
            .writeText(marionSnapshot(Region(context), marionTargets()).toString())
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
        val reference = input.resolve("marion-reference.json").readText()
        assertTrue("Marion package bytes, owner or geometry changed after upgrade",
            marionSnapshot(region, marionTargets()).toString() == reference)
        val clackamas = region.parcelPackages.single { it.id == "clackamas-parcels" }
        val largest = ParcelDatabase.open(clackamas.parcelFile).use { db ->
            db.rawQuery("SELECT parcel_key, length(geometry) AS size FROM parcels ORDER BY size DESC LIMIT 1", null).use {
                assertTrue(it.moveToFirst())
                assertTrue("A real Clackamas polygon should exercise chunked reads", it.getInt(1) > 512 * 1024)
                it.getString(0)
            }
        }
        assertNotNull("Large real Clackamas polygon lookup", ParcelDatabase.lookup(clackamas, largest)?.geometry())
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

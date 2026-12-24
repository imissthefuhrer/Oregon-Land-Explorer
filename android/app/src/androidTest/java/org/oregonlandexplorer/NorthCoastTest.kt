package org.oregonlandexplorer

import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onData
import androidx.test.espresso.action.ViewActions.click
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.File
import java.security.MessageDigest
import org.hamcrest.Matchers
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng

class NorthCoastTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val input = File(context.filesDir, "acceptance")
    private val store = PackageStore(context)

    private fun markers(packs: List<MapPackage>) = JSONArray(packs.sortedBy { it.id }.map {
        "${it.id}:${it.enabled}:${PackageStore.sha(File(it.directory, "manifest.json"))}"
    }).toString()

    @Test fun prepareExistingMaps() {
        checkOffline()
        assertEquals(10L, context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode)
        store.installBundled()
        input.resolve("Marion-County-Offline-v0.6.0.zip").inputStream().use { assertEquals(18, store.importDownload(it)) }
        input.resolve("Clackamas-and-Oregon-Public-Lands.zip").inputStream().use { assertEquals(8, store.importDownload(it)) }
        store.enableCountyMaps()
        val region = Region(context)
        assertEquals(115870, region.ownerPackages.single().manifest.getInt("owner_count"))
        assertEquals(6, region.publicLandPackages.size)
        input.resolve("existing.json").writeText(markers(store.installed()))
    }

    @Test fun installAndTapOffline() {
        checkOffline()
        assertEquals(11L, context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode)
        val existing = input.resolve("existing.json").readText()
        val fixtures = JSONObject(input.resolve("coast-points.json").readText())
        val id = fixtures.getString("id")
        assertEquals(existing, markers(store.installed().filter { it.id != "north-coast-outdoors" && it.id != id }))
        input.resolve("coast.zip").inputStream().use { assertEquals(2, store.importDownload(it)) }
        assertEquals(existing, markers(store.installed().filter { it.id != "north-coast-outdoors" && it.id != id }))
        val region = Region(context)
        val count = fixtures.getInt("parcel_count")
        assertEquals(count, region.parcelPackages.single { it.id == id }.manifest.getInt("parcel_count"))
        assertEquals(115870, region.ownerPackages.single().manifest.getInt("owner_count"))
        assertEquals(6, region.publicLandPackages.size)
        val cases = fixtures.getJSONArray("cases")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val deadline = SystemClock.elapsedRealtime() + 45000
            var ready = false
            while (!ready && SystemClock.elapsedRealtime() < deadline) {
                scenario.onActivity { ready = it.ready && it.mapReadyMs > 0 }
                if (!ready) Thread.sleep(150)
            }
            assertTrue("Offline renderer did not start", ready)
            for (index in 0 until cases.length()) {
                val fixture = cases.getJSONObject(index)
                val point = LatLng(fixture.getDouble("lat"), fixture.getDouble("lon"))
                assertTrue(region.contains(point.latitude, point.longitude))
                val hits = region.select(point.latitude, point.longitude)
                val chosen = hits.indexOfFirst { it.field("parcel_key") == fixture.getString("key") }
                assertTrue("Fixture parcel absent near ${fixture.getString("label")}", chosen >= 0)
                val owner = hits[chosen].field("OWNERNAME")
                val digest = owner?.let { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }
                assertEquals(if (fixture.isNull("owner_sha256")) null else fixture.getString("owner_sha256"), digest)
                scenario.onActivity { it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(point, 17.0)) }
                Thread.sleep(1300)
                val screen = IntArray(2)
                scenario.onActivity {
                    it.mapView.getLocationOnScreen(screen)
                    val pixel = it.map!!.projection.toScreenLocation(point)
                    screen[0] += pixel.x.toInt()
                    screen[1] += pixel.y.toInt()
                }
                assertTrue(device.click(screen[0], screen[1]))
                if (hits.size > 1) {
                    assertTrue(device.wait(Until.hasObject(By.text("Overlapping parcels")), 8000))
                    onData(Matchers.anything()).atPosition(chosen).perform(click())
                }
                assertTrue(device.wait(Until.hasObject(By.text("Property details")), 10000))
                if (owner != null) assertTrue("Assessor owner name missing in the property sheet",
                    device.hasObject(By.text("Assessor owner: $owner")))
                var rendered = false
                repeat(30) {
                    if (!rendered) {
                        scenario.onActivity {
                            val map = it.map!!
                            rendered = map.queryRenderedFeatures(map.projection.toScreenLocation(point), "selected-fill").isNotEmpty()
                        }
                        if (!rendered) Thread.sleep(200)
                    }
                }
                assertTrue("Selection did not render near ${fixture.getString("label")}", rendered)
                device.pressBack()
            }
        }
        val report = JSONObject().put("result", "PASS").put("parcel_count", count)
            .put("owner_count", fixtures.getInt("owner_count")).put("offline_taps", cases.length())
        input.resolve("coast-report.json").writeText(report.toString())
    }

    private fun checkOffline() {
        assertEquals("1", device.executeShellCommand("settings get global airplane_mode_on").trim())
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(android.Manifest.permission.INTERNET))
    }
}

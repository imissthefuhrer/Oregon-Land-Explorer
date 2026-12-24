package org.oregonlandexplorer

import android.os.Debug
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import java.io.File

class CountyExpansionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val input = File(context.filesDir, "acceptance")
    private val originalCounties = setOf("41005", "41007", "41041", "41047", "41057")
    private val newCounties = setOf("41003", "41043", "41053", "41067", "41071")

    @Test fun importCounty() {
        assertEquals(16L, context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode)
        val archive = input.resolve(args.getString("archive") ?: error("Missing archive argument"))
        val store = PackageStore(context)
        val before = store.installed().associate { it.id to PackageStore.sha(File(it.directory, "manifest.json")) }
        archive.inputStream().use { assertTrue(store.importDownload(it) >= 2) }
        assertTrue(archive.delete())
        val after = store.installed().associate { it.id to PackageStore.sha(File(it.directory, "manifest.json")) }
        assertTrue(before.all { (id, sha) -> after[id] == sha })
    }

    @Test fun inspectOffline() {
        assertEquals(16L, context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode)
        assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(android.Manifest.permission.INTERNET))
        val region = Region(context)
        val files = input.listFiles { file -> file.name.endsWith(".points.json") }!!.sortedBy { it.name }
        assertTrue(files.isNotEmpty())
        val fixtures = files.map { JSONObject(it.readText()) }
        val available = region.parcelPackages.map { it.manifest.optString("county") }.toSet()
        if (args.getString("tenCounties") == "true") {
            assertTrue(available.containsAll(originalCounties + newCounties))
            assertEquals(6, region.publicLandPackages.size)
            assertEquals(115870, region.ownerPackages.single().manifest.getInt("owner_count"))
            val signedUpdate = input.resolve("ownership-v0100.olerules")
            signedUpdate.inputStream().use { OwnershipRules.install(context, it) }
            assertEquals(19L, OwnershipRules.revision)
            val canonical = OwnershipRules.resolver.recognize("Confederated Tribes of the Grand Ronde Community of Oregon")
            assertEquals("tribe:confederated-tribes-of-the-grand-ronde-community-of-oregon", canonical.id)
            assertEquals(canonical.id,
                OwnershipRules.resolver.recognize("CONFEDERATED TRIBES OF THE GRAND RONDE C").id)
            assertEquals(canonical.id,
                OwnershipRules.resolver.recognize("CONFEDERATED TRIBES OF GRAND RONDE COMM").id)
            assertEquals("us-or:oprd", OwnershipRules.resolver.recognize("STATE OF OREGON PRKS/REC DEPT").id)
            assertEquals("private:prks rec dept llc", OwnershipRules.resolver.recognize("PRKS/REC DEPT LLC").id)
        }
        val requested = fixtures.map { it.getString("county") }.toSet()
        assertTrue(available.containsAll(requested))
        fun point(row: JSONObject) = LatLng(row.getDouble("latitude"), row.getDouble("longitude"))
        for (fixture in fixtures) {
            val targets = fixture.getJSONArray("points")
            for (index in 0 until targets.length()) {
                val row = targets.getJSONObject(index)
                val p = point(row)
                val hit = region.select(p.latitude, p.longitude).single { it.field("parcel_key") == row.getString("key") }
                val name = hit.field(if (row.optBoolean("historical")) "REPORTED_OWNERNAME" else "OWNERNAME")
                val digest = name?.let { n ->
                    java.security.MessageDigest.getInstance("SHA-256").digest(n.toByteArray())
                        .joinToString("") { "%02x".format(it) }
                }
                assertEquals(if (row.isNull("owner_sha256")) null else row.getString("owner_sha256"), digest)
                val details = PropertyDetails(hit, region.publicLandAt(p.latitude, p.longitude))
                if (name != null) {
                    if (row.optBoolean("historical")) assertEquals(name, details.historicalOwner)
                    else assertEquals(name, details.assessorOwner)
                }
            }
        }
        val memory = JSONArray()
        fun pss() = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun await(check: (MainActivity) -> Boolean) {
                val deadline = SystemClock.elapsedRealtime() + 25000
                while (SystemClock.elapsedRealtime() < deadline) {
                    var ready = false
                    scenario.onActivity { ready = check(it) }
                    if (ready) return
                    Thread.sleep(150)
                }
                fail("Map or parcel highlight did not settle")
            }
            await { it.ready && it.mapReadyMs > 0 }
            val boundaryPoints = fixtures.associate {
                it.getString("county") to point(it.getJSONArray("points").getJSONObject(2))
            }
            val crossingOrder = listOf("41053", "41071", "41067", "41043", "41003")
            val tests = crossingOrder.mapNotNull(boundaryPoints::get)
            if (args.getString("tenCounties") == "true") {
                assertTrue(boundaryPoints.getValue("41053").distanceTo(boundaryPoints.getValue("41071")) < 3000)
                assertTrue(boundaryPoints.getValue("41043").distanceTo(boundaryPoints.getValue("41003")) < 4000)
            }
            repeat(3) {
                for (tap in tests) {
                    val exact = region.select(tap.latitude, tap.longitude)
                    scenario.onActivity { activity ->
                        activity.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(tap, 15.0))
                        if (exact.size == 1) assertTrue(activity.selectParcel(tap))
                    }
                    await { activity ->
                        val map = activity.map!!
                        val location = map.projection.toScreenLocation(tap)
                        map.queryRenderedFeatures(location, *region.parcelLayerIds.toTypedArray()).isNotEmpty() &&
                          (exact.size != 1 || map.queryRenderedFeatures(location, "selected-point").isNotEmpty())
                    }
                }
                memory.put(pss())
            }
        }
        assertTrue("Navigation PSS growth exceeded 96 MiB: $memory", memory.getInt(2) - memory.getInt(0) < 96 * 1024)
        input.resolve("expansion-result.json").writeText(JSONObject().put("county_count", available.count { it.startsWith("41") })
            .put("tested_counties", JSONArray(requested.toList())).put("navigation_pss_kib", memory).toString())
    }
}

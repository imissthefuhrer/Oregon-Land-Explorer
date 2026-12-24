package org.oregonlandexplorer

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Debug
import android.os.SystemClock
import android.provider.MediaStore
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onData
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import org.hamcrest.Matchers
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.style.layers.Property
import java.io.File

class OregonExpansionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val input = File(context.filesDir, "acceptance")
    private val device = UiDevice.getInstance(instrumentation)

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
        val preservedPackages = region.packages.filter {
            it in parcelPacks || it.id in setOf(
                "marion-outdoors", "marion-private-owners", "gervais-original-aerial", "gervais-original-parcels",
                "willamette-silver-outdoors"
            )
        }.sortedBy { it.id }
        return JSONObject()
            .put("owner_database", PackageStore.sha(File(ownerPack.directory, "owners.sqlite")))
            .put("parcel_databases", packageHashes)
            .put("package_versions", JSONArray(preservedPackages.map {
                "${it.id}:${it.enabled}:${PackageStore.sha(File(it.directory, "manifest.json"))}"
            }))
            .put("selections", selections)
    }

    private fun marionTargets(): JSONArray {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        return context.assets.open("county-catalog.json").bufferedReader().use {
            JSONObject(it.readText()).getJSONArray("selection_targets")
        }.also { assertEquals(7, it.length()) }
    }

    @Test fun importMarionBeforeUpgrade() {
        val store = PackageStore(context)
        store.installBundled()
        File(context.filesDir, "acceptance/Marion-County-Offline-v0.6.0.zip").inputStream().use {
            assertEquals(18,store.importDownload(it))
        }
        store.enableCountyMaps()
        input.resolve("gervais-original-aerial.olepack").inputStream().use { store.importPackage(it) }
        store.setEnabled("gervais-original-parcels", false)
        input.resolve("marion-reference.json")
            .writeText(marionSnapshot(Region(context), marionTargets()).toString())
    }

    private fun checkOffline() {
        assertEquals("1", device.executeShellCommand("settings get global airplane_mode_on").trim())
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.INTERNET))
    }

    private fun ready(scenario: ActivityScenario<MainActivity>, condition: (MainActivity) -> Boolean = { true }) {
        val deadline = SystemClock.elapsedRealtime() + 600000
        while (SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            scenario.onActivity { ready = it.ready && condition(it) }
            if (ready) return
            if (device.hasObject(By.text("Import results")) && device.hasObject(By.textContains("0 of 1 files imported"))) {
                val message = device.findObject(By.textContains("0 of 1 files imported"))?.text
                fail("Expansion import failed: $message")
            }
            Thread.sleep(250)
        }
        fail("Offline map did not become ready")
    }

    private fun menu(item: String) {
        onView(withText("Region")).perform(click())
        onData(Matchers.equalTo(item)).perform(click())
    }

    @Test fun importExpansionOffline() {
        checkOffline()
        val bundleName = "Clackamas-and-Oregon-Public-Lands.zip"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, bundleName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
        try {
            context.contentResolver.openOutputStream(uri)!!.use { out ->
                input.resolve(bundleName).inputStream().use { it.copyTo(out, 65536) }
            }
            context.contentResolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
            assertTrue(input.resolve(bundleName).delete())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                ready(scenario)
                menu("Import complete county ZIP")
                if (!device.wait(Until.hasObject(By.text(bundleName)), 3000)) {
                    device.findObject(By.desc("Show roots"))?.click()
                    device.wait(Until.findObject(By.text("Downloads")), 5000)?.click()
                }
                val file = device.findObject(UiSelector().text(bundleName))
                assertTrue("Expansion ZIP missing from Android Files", file.waitForExists(10000))
                file.longClick()
                val open = device.wait(Until.findObject(By.text("Open")), 5000)
                    ?: device.findObject(By.text("OPEN")) ?: device.findObject(By.desc("Open"))
                    ?: device.findObject(By.res("com.google.android.documentsui", "action_menu_select"))
                    ?: device.findObject(By.res("com.android.documentsui", "action_menu_select"))
                assertNotNull("Files did not offer ZIP document selection", open)
                val started = SystemClock.elapsedRealtime()
                open!!.click()
                ready(scenario) {
                    val region = it.region!!
                    region.publicLandPackages.size == 6 && region.packages.any { pack -> pack.id == "north-willamette-outdoors" }
                        && region.parcelPackages.any { pack -> pack.id == "clackamas-parcels" }
                }
                assertTrue(device.wait(Until.hasObject(By.textContains("8 map packages installed")), 5000))
                input.resolve("import-report.json").writeText(JSONObject()
                    .put("result", "PASS").put("packages", 8)
                    .put("files_picker_import_ms", SystemClock.elapsedRealtime() - started).toString())
            }
        } finally {
            context.contentResolver.delete(uri, null, null)
        }
    }

    private fun checkParksUpdateAndRollback(store: PackageStore) {
        val parks = store.installed().single { it.id == "oregon-parks" }
        val before = store.installed().associate { it.id to it.directory }
        val failed = runCatching {
            input.resolve("parks-invalid.olepack").inputStream().use { store.importDownload(it) }
        }.exceptionOrNull()
        assertTrue("Corrupt park update must fail its checksum", failed?.message?.contains("Checksum mismatch") == true)
        assertEquals(before, store.installed().associate { it.id to it.directory })
        input.resolve("parks-update.olepack").inputStream().use { assertEquals(1, store.importDownload(it)) }
        assertTrue(store.hasPrevious(parks.id))
        val advanced = store.installed().single { it.id == parks.id }
        assertEquals(parks.manifest.getInt("revision") + 1, advanced.manifest.getInt("revision"))
        store.rollback(parks.id)
        assertEquals(before, store.installed().associate { it.id to it.directory })
    }

    private fun memory(): JSONObject {
        val info = Debug.MemoryInfo()
        Debug.getMemoryInfo(info)
        return JSONObject().put("pss_kib", info.totalPss)
            .put("native_alloc_bytes", Debug.getNativeHeapAllocatedSize())
            .put("directory_cache_bytes", LocalTiles.cacheBytes())
            .put("fd_count", File("/proc/self/fd").list()?.size ?: -1)
    }

    private fun installedPackageMarkers(): JSONArray = JSONArray(PackageStore(context).installed().sortedBy { it.id }.map {
        "${it.id}:${it.enabled}:${PackageStore.sha(File(it.directory, "manifest.json"))}:${it.payloadBytes}"
    })

    @Test fun rememberV07InstalledPackages() {
        checkOffline()
        assertEquals(9L, context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode)
        val markers = installedPackageMarkers()
        assertTrue(markers.length() >= 26)
        input.resolve("v07-packages.json").writeText(markers.toString())
    }

    @Test fun exploreInstalledOffline() {
        checkOffline()
        val store = PackageStore(context)
        checkParksUpdateAndRollback(store)
        assertFalse("Existing parcel enable preference lost", store.installed().single { it.id == "gervais-original-parcels" }.enabled)
        val region = Region(context)
        val reference = input.resolve("marion-reference.json").readText()
        assertTrue("Marion package bytes, owner or geometry changed after upgrade",
            marionSnapshot(region, marionTargets()).toString() == reference)
        val clackamas = region.parcelPackages.single { it.id == "clackamas-parcels" }
        assertEquals(164101, clackamas.manifest.getInt("parcel_count"))
        val large = JSONObject(input.resolve("largest-clackamas.json").readText())
        assertTrue("A real Clackamas polygon should exercise chunked reads", large.getInt("bytes") > 512 * 1024)
        assertTrue("Exact lookup missed the largest Clackamas parcel", ParcelDatabase.hits(
            clackamas, large.getDouble("lat"), large.getDouble("lon")
        ).any { it.getStringProperty("parcel_key") == large.getString("key") })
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
                    val selected = region.select(lat,lon).single {
                        it.getNumberProperty("OBJECTID").toLong() == point.getLong("object_id") &&
                            it.getStringProperty("source_package") == clackamas.manifest.getString("name")
                    }
                    assertTrue(selected.getProperty("OWNERNAME")?.isJsonNull != false)
                    assertFalse("Clackamas tax lot missing at fixture", selected.getStringProperty("TAXLOT").isNullOrBlank())
                } else {
                    assertTrue(region.publicLandAt(lat,lon).any { it.pack.id == id && it.agency == point.getString("agency") })
                }
            }
        }
        store.setEnabled("oregon-parks",false)
        assertFalse(Region(context).publicLandPackages.any { it.id=="oregon-parks" })
        store.setEnabled("oregon-parks",true)

        val navigationPss = JSONArray()
        val targets = marionTargets()
        val report = JSONObject().put("largest_clackamas_geometry_bytes", large.getInt("bytes"))
            .put("marion_owners", 115870).put("real_polygon_and_gap_checks", cases.length())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            ready(scenario)
            fun layers(parcels: String, publicLand: String) {
                scenario.onActivity { activity ->
                    val style = activity.map!!.style!!
                    assertEquals(parcels, style.getLayer("parcel-line-clackamas-parcels")!!.visibility.value)
                    assertEquals(publicLand, style.getLayer("public-land-fill-oregon-parks")!!.visibility.value)
                }
            }
            layers(Property.VISIBLE, Property.VISIBLE)
            onView(withText("Parcels")).perform(click())
            layers(Property.NONE, Property.VISIBLE)
            val park = (0 until cases.length()).map(cases::getJSONObject).first { it.getString("package") == "oregon-parks" }
            inspect(scenario, LatLng(park.getDouble("lat"), park.getDouble("lon")))
            assertTrue("Public-land details did not open with parcel outlines hidden",
                device.wait(Until.hasObject(By.text("Public-land records")), 15000))
            assertTrue(device.hasObject(By.textContains("Oregon Parks and Recreation Department")))
            assertTrue(device.hasObject(By.textContains("Generally open for recreation in designated visitor areas")))
            device.pressBack()
            report.put("park_popup_with_parcels_hidden", true)
            menu("Hide public-land shading")
            layers(Property.NONE, Property.NONE)
            onView(withText("Parcels")).perform(click())
            layers(Property.VISIBLE, Property.NONE)
            menu("Show public-land shading")
            layers(Property.VISIBLE, Property.VISIBLE)
            onView(withText("Layers")).perform(click())
            onView(withText("Aerial")).perform(click())
            ready(scenario) { it.map!!.style!!.getLayer("aerial-gervais-original-aerial")?.visibility?.value == Property.VISIBLE }
            onView(withText("Layers")).perform(click())
            onView(withText("Outdoor")).perform(click())
            ready(scenario) { it.map!!.style!!.getLayer("aerial-gervais-original-aerial")?.visibility?.value == Property.NONE }
            val points = (0 until targets.length()).map { targets.getJSONObject(it).let { p ->
                LatLng(p.getDouble("latitude"), p.getDouble("longitude"))
            } } + (0 until cases.length()).map { cases.getJSONObject(it).let { p ->
                LatLng(p.getDouble("lat"), p.getDouble("lon"))
            } }
            // Audited interior points on opposite sides of the Marion–Clackamas county line.
            for ((county, point) in listOf(
                "41047" to LatLng(45.2736789, -122.82),
                "41005" to LatLng(45.2743789, -122.82)
            )) {
                scenario.onActivity {
                    assertTrue(it.region!!.contains(point.latitude, point.longitude))
                    it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(point, 17.0))
                }
                assertTrue(region.select(point.latitude, point.longitude).any {
                    it.getStringProperty("parcel_key").startsWith("$county:")
                })
                Thread.sleep(1000)
            }
            report.put("county_border_points", 2)
            val marion = targets.getJSONObject(0)
            val marionPoint = LatLng(marion.getDouble("latitude"), marion.getDouble("longitude"))
            val expectedName = JSONObject(reference).getJSONArray("selections").getJSONObject(0).getString("owner")
            val index = region.select(marionPoint.latitude, marionPoint.longitude)
                .indexOfFirst { it.getStringProperty("parcel_key") == marion.getString("parcel_key") }
            assertTrue("Verified Marion parcel missing before popup", index >= 0)
            inspect(scenario, marionPoint)
            if (device.wait(Until.hasObject(By.text("Overlapping parcels")), 3000)) {
                onData(Matchers.anything()).atPosition(index).perform(click())
            }
            assertTrue("Marion property popup did not open", device.wait(Until.hasObject(By.text("Property details")), 15000))
            assertTrue("Marion sheet did not show the verified owner", device.hasObject(By.text("Assessor owner: $expectedName")))
            device.pressBack()
            report.put("marion_real_owner_popup", true)
            repeat(600) { index ->
                val point = points[(index / 5) % points.size]
                scenario.onActivity { activity ->
                    activity.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(
                        LatLng(point.latitude + (index % 3 - 1) * .0008, point.longitude),
                        doubleArrayOf(10.0, 13.0, 15.0, 17.0)[index % 4]))
                }
                if (index % 12 == 0) navigationPss.put(memory())
                Thread.sleep(100)
            }
            Thread.sleep(4000)
            report.put("settled", memory())
            assertNull(LocalTiles.lastError)
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            ready(scenario)
            scenario.recreate()
            ready(scenario)
            layers(Property.VISIBLE, Property.VISIBLE)
            scenario.onActivity { assertEquals(6, it.region!!.publicLandPackages.size) }
            verifyGps(scenario, points.last())
            report.put("gps_recenter", true).put("activity_recreation", true)
            assertNull(LocalTiles.lastError)
            assertTrue(LocalTiles.cacheBytes() <= 8 * 1024 * 1024)
        }
        input.resolve("exploration-report.json").writeText(report.put("result", "PASS")
            .put("navigation_moves", 600).put("navigation_samples", navigationPss).toString())
    }

    private fun inspect(scenario: ActivityScenario<MainActivity>, point: LatLng) {
        scenario.onActivity { it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(point, 17.0)) }
        Thread.sleep(1200)
        val target = IntArray(2)
        scenario.onActivity {
            val pixel = it.map!!.projection.toScreenLocation(point)
            it.mapView.getLocationOnScreen(target)
            target[0] += pixel.x.toInt()
            target[1] += pixel.y.toInt()
        }
        assertTrue("Map tap was not injected", device.click(target[0], target[1]))
    }

    @Test fun fieldSelectionOffline() {
        checkOffline()
        assertEquals(10L, context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode)
        assertEquals(input.resolve("v07-packages.json").readText(), installedPackageMarkers().toString())
        val metro = LatLng(45.303983039688205, -122.697225887786)
        val outsideMetro = LatLng(45.30225197918264, -122.6972177971598)
        val conflictingLand = LatLng(45.41875180424785, -122.18733490758459)
        val privateLand = LatLng(45.49272416193365, -122.27303817883669)
        val park = LatLng(45.29979252154192, -122.37411415001583)
        val report = JSONObject()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            ready(scenario)
            val region = Region(context)
            fun boundingParcel(point: LatLng, objectId: Long) =
                region.select(point.latitude, point.longitude).single { it.getNumberProperty("OBJECTID").toLong() == objectId }

            val metroParcel = boundingParcel(metro, 77256)
            assertEquals(metroParcel.field("parcel_key"), boundingParcel(outsideMetro, 77256).field("parcel_key"))
            val metroEvidence = region.publicLandAt(metro.latitude, metro.longitude)
            assertEquals(Ownership.UNKNOWN, PropertyDetails(metroParcel, metroEvidence).parcelOwnership)
            metroParcel.addStringProperty("OWNERNAME", "Example Timber LLC")
            val conflicting = PropertyDetails(metroParcel, metroEvidence)
            assertEquals("Ownership records differ", conflicting.headline)
            assertEquals(Ownership.PRIVATE, conflicting.parcelOwnership)
            assertEquals(Ownership.PUBLIC, conflicting.pointOwnership)
            val overlappingEvidence = region.publicLandAt(conflictingLand.latitude, conflictingLand.longitude)
            assertEquals(setOf(Ownership.PRIVATE, Ownership.PUBLIC), overlappingEvidence.mapNotNull { it.owner?.kind }.toSet())
            assertEquals(Ownership.PRIVATE, PropertyDetails(null, region.publicLandAt(privateLand.latitude, privateLand.longitude)).pointOwnership)
            assertTrue(region.publicLandAt(park.latitude, park.longitude).map { it.pack.id }.distinct().size >= 3)

            fun waitForText(text: String) {
                assertTrue("Missing sheet text: $text", device.wait(Until.hasObject(By.text(text)), 12000))
            }
            fun assertRendered(point: LatLng) {
                val deadline = SystemClock.elapsedRealtime() + 8000
                var rendered = false
                while (!rendered && SystemClock.elapsedRealtime() < deadline) {
                    scenario.onActivity {
                        val map = it.map!!
                        val pixel = map.projection.toScreenLocation(point)
                        rendered = map.queryRenderedFeatures(pixel, "selected-fill").isNotEmpty()
                    }
                    if (!rendered) Thread.sleep(100)
                }
                assertTrue("Yellow selection fill did not render at the selected location", rendered)
            }
            fun select(point: LatLng, headline: String, parcel: Boolean = true) {
                inspect(scenario, point)
                waitForText(if (parcel) "Property details" else "Public-land records")
                waitForText(headline)
                assertRendered(point)
            }
            fun capture(name: String) {
                Thread.sleep(500)
                assertTrue("Could not capture $name", device.takeScreenshot(input.resolve("field-$name.png")))
            }
            fun close() {
                assertTrue(device.pressBack())
                assertTrue(device.wait(Until.gone(By.desc("Close property details")), 5000))
            }

            select(metro, "Publicly owned land reported")
            waitForText("Reported landowner: Metro")
            waitForText("Management: Local government")
            waitForText("Public access: Access information unavailable")
            waitForText("Parcel area: 72.97 acres")
            assertFalse(device.hasObject(By.textContains("Tax lot:")))
            capture("metro")
            device.findObject(By.desc("Collapse property details")).click()
            assertTrue(device.wait(Until.hasObject(By.desc("Expand property details")), 5000))
            assertRendered(metro)
            capture("collapsed")
            device.findObject(By.desc("Expand property details")).click()
            assertTrue(device.wait(Until.hasObject(By.desc("Collapse property details")), 5000))
            repeat(4) {
                if (!device.hasObject(By.text("Technical details"))) device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, .85f)
            }
            waitForText("Technical details")
            device.findObject(By.text("Technical details")).click()
            assertTrue(device.wait(Until.hasObject(By.textContains("Tax lot:")), 5000))
            device.findObject(By.desc("Collapse property details")).click()
            assertTrue(device.wait(Until.hasObject(By.desc("Expand property details")), 5000))
            select(outsideMetro, "Ownership unknown")
            assertFalse(device.hasObject(By.text("Reported landowner: Metro")))
            capture("unknown")
            close()
            select(conflictingLand, "Ownership records differ")
            assertTrue(device.hasObject(By.textContains("Portland General Electric")))
            assertTrue(device.hasObject(By.textContains("USDA Forest Service")))
            capture("conflicting")
            close()
            select(privateLand, "Privately owned land reported", parcel = false)
            waitForText("Reported landowner: Private owner (name unavailable)")
            capture("private")
            close()

            onView(withText("Parcels")).perform(click())
            select(park, "Publicly owned land reported", parcel = false)
            waitForText("Reported landowner: Oregon Parks and Recreation Department")
            repeat(4) {
                if (!device.hasObject(By.text("Select public-land boundary"))) device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, .85f)
            }
            waitForText("Select public-land boundary")
            device.findObject(By.text("Select public-land boundary")).click()
            waitForText("Public-land boundaries")
            device.findObject(By.textContains("Milo McIver State Park · Owned or managed")).click()
            assertRendered(park)
            capture("park")
            close()
            onView(withText("Parcels")).perform(click())
            onView(withText("Legend")).perform(click())
            waitForText("Map legend")
            capture("legend")
            device.pressBack()

            val samples = JSONArray()
            val testPoints = listOf(metro to "Publicly owned land reported", outsideMetro to "Ownership unknown",
                conflictingLand to "Ownership records differ")
            System.gc()
            Thread.sleep(1000)
            val before = memory()
            repeat(15) { index ->
                val (point, headline) = testPoints[index % testPoints.size]
                select(point, headline)
                close()
                if (index % 3 == 2) samples.put(memory())
            }
            System.gc()
            Thread.sleep(2000)
            val after = memory()
            assertTrue("Selection loop grew settled PSS by more than 48 MiB: $before -> $after",
                after.getInt("pss_kib") - before.getInt("pss_kib") <= 48 * 1024)
            assertTrue(LocalTiles.cacheBytes() <= 8 * 1024 * 1024)
            report.put("selection_cycles", 15).put("before", before).put("after", after).put("samples", samples)
        }
        input.resolve("field-selection-report.json").writeText(report.put("result", "PASS").toString())
    }

    private fun verifyGps(scenario: ActivityScenario<MainActivity>, point: LatLng) {
        device.executeShellCommand("pm grant ${context.packageName} android.permission.ACCESS_FINE_LOCATION")
        device.executeShellCommand("pm grant ${context.packageName} android.permission.ACCESS_COARSE_LOCATION")
        device.executeShellCommand("appops set ${context.packageName} android:mock_location allow")
        val manager = context.getSystemService(LocationManager::class.java)
        val provider = LocationManager.GPS_PROVIDER
        manager.addTestProvider(provider, false, true, false, false, true, true, true, 1, 1)
        manager.setTestProviderEnabled(provider, true)
        try {
            onView(withText("GPS")).perform(click())
            manager.setTestProviderLocation(provider, Location(provider).apply {
                latitude = point.latitude
                longitude = point.longitude
                accuracy = 5f
                time = System.currentTimeMillis()
                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            })
            Thread.sleep(2500)
            scenario.onActivity {
                val target = it.map!!.cameraPosition.target!!
                assertEquals(point.latitude, target.latitude, .002)
                assertEquals(point.longitude, target.longitude, .002)
            }
        } finally {
            manager.removeTestProvider(provider)
        }
    }
}

package org.oregonlandexplorer

import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import org.junit.Assert.*
import org.junit.Test
import org.junit.After
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class RegionImportTest {
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private val context=instrumentation.targetContext
    private val device=UiDevice.getInstance(instrumentation)
    private fun waitReady(s: ActivityScenario<MainActivity>) {
        val deadline=SystemClock.elapsedRealtime()+60000;var ready=false
        while(!ready && SystemClock.elapsedRealtime()<deadline) { s.onActivity { ready=it.ready };Thread.sleep(250) }
        assertTrue("Map not ready",ready)
    }
    private fun evidence(name: String, text: String) {
        val values=android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,name)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE,"text/plain")
            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,"Download/ole-evidence")
        }
        val uri=context.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,values)!!
        context.contentResolver.openOutputStream(uri)!!.bufferedWriter().use { it.write(text) }
    }
    private fun clickSystemText(text: String) {
        // DocumentsUI can replace rows during indexing. UiObject resolves its
        // selector afresh for each click; UiObject2 retains a stale node.
        val configuration=androidx.test.uiautomator.Configurator.getInstance()
        val idleTimeout=configuration.waitForIdleTimeout
        configuration.setWaitForIdleTimeout(0)
        try {
            val deadline=SystemClock.elapsedRealtime()+30000
            while(SystemClock.elapsedRealtime()<deadline) {
                try {
                    val node=device.findObject(androidx.test.uiautomator.UiSelector().text(text))
                    if(node.waitForExists(1000) && node.click()) return
                } catch(missing: androidx.test.uiautomator.UiObjectNotFoundException) { /* Reacquire current row. */ }
                Thread.sleep(200)
            }
            fail("Cannot click system document item: $text")
        } finally { configuration.setWaitForIdleTimeout(idleTimeout) }
    }
    @After fun collectSystemUi() {
        device.executeShellCommand("screencap -p /sdcard/Download/ole-evidence/final-system-ui.png")
        val hierarchy=ByteArrayOutputStream();device.dumpWindowHierarchy(hierarchy)
        evidence("final-system-ui.xml",hierarchy.toString("UTF-8"))
    }
    private fun publishPickerFixture(): Pair<android.net.Uri,String> {
        // Publish atomically through MediaStore, like a browser download. Direct
        // adb writes can race Android 15 scoped-storage indexing and permissions.
        val values=android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,"parcel-import-${SystemClock.elapsedRealtime()}.olepack")
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE,"application/octet-stream")
            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,"Download")
            put(android.provider.MediaStore.MediaColumns.IS_PENDING,1)
        }
        val uri=context.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,values)!!
        instrumentation.context.assets.open("test-packs/gervais-countryside.olepack").use { input ->
            context.contentResolver.openOutputStream(uri)!!.use { input.copyTo(it) }
        }
        context.contentResolver.update(uri,android.content.ContentValues().apply { put(android.provider.MediaStore.MediaColumns.IS_PENDING,0) },null,null)
        val name=context.contentResolver.query(uri,arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME),null,null,null)!!.use { c -> assertTrue(c.moveToFirst());c.getString(0) }
        return uri to name
    }
    @Test fun importUsingAndroidDocumentPickerAndRenderDestinationsOffline() {
        device.executeShellCommand("mkdir -p /sdcard/Download/ole-evidence")
        device.executeShellCommand("cmd connectivity airplane-mode enable")
        device.executeShellCommand("svc wifi disable");device.executeShellCommand("svc data disable")
        assertEquals("1",device.executeShellCommand("settings get global airplane_mode_on").trim())
        assertEquals(PackageManager.PERMISSION_GRANTED,context.checkSelfPermission(Manifest.permission.INTERNET))
        val (downloadUri,documentName)=publishPickerFixture()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitReady(scenario)
            onView(withText("Region")).perform(click())
            onView(withText("Import .olepack from Downloads")).perform(click())
            assertTrue("Android document picker did not open",device.wait(Until.hasObject(By.pkg("com.google.android.documentsui")),10000) || device.wait(Until.hasObject(By.pkg("com.android.documentsui")),10000))
            // Downloads may be the initial location or selected from the navigation drawer.
            if(!device.hasObject(By.text(documentName))) {
                device.waitForIdle(2000)
                device.findObject(By.desc("Show roots"))?.click()
                clickSystemText("Downloads")
            }
            val document=device.wait(Until.findObject(By.text(documentName)),10000)
            if(document==null) device.executeShellCommand("uiautomator dump /sdcard/Download/ole-evidence/picker.xml")
            assertNotNull("Downloaded package not shown in picker",document)
            device.executeShellCommand("screencap -p /sdcard/Download/ole-evidence/document-picker.png")
            clickSystemText(documentName)
            val importDeadline=SystemClock.elapsedRealtime()+90000
            var imported=false
            while(!imported && SystemClock.elapsedRealtime()<importDeadline) {
                scenario.onActivity { a -> imported=a.ready && a.region?.packages?.any { it.id=="gervais-countryside" && it.enabled }==true }
                Thread.sleep(250)
            }
            assertTrue("Document import did not activate the validated package",imported)
            // The private installed copy must keep working after Downloads removal.
            assertEquals(1,context.contentResolver.delete(downloadUri,null,null))
            scenario.onActivity { a ->
                assertTrue(a.region!!.packages.any { it.id=="gervais-countryside" && it.enabled })
                assertTrue(a.region!!.containsParcel(45.114,-122.932))
            }
            // Independent second region import uses the exact same validated importer.
            PackageStore(context).importPackage(instrumentation.context.assets.open("test-packs/silver-falls.olepack"))
            scenario.recreate();waitReady(scenario)
            val targets=listOf(Triple("gervais",LatLng(45.108,-122.897),"roads"),Triple("st-louis",LatLng(45.114,-122.932),"trails"),Triple("willamette",LatLng(45.085,-123.045),"trails"),Triple("silver-falls",LatLng(44.877,-122.655),"trails"))
            for((name,point,layer) in targets) {
                scenario.onActivity { a ->
                    assertTrue("Base missing $name",a.region!!.contains(point.latitude,point.longitude))
                    assertTrue("Parcel coverage missing $name",a.region!!.containsParcel(point.latitude,point.longitude))
                    a.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(point,15.0))
                }
                Thread.sleep(4500)
                scenario.onActivity { a ->
                    val rect=android.graphics.RectF(0f,0f,a.mapView.width.toFloat(),a.mapView.height.toFloat())
                    assertTrue("No rendered $layer at $name",a.map!!.queryRenderedFeatures(rect,*if(layer=="trails") arrayOf("trails","shared","uncertain") else arrayOf(layer)).isNotEmpty())
                    if(name=="st-louis") assertTrue("Ponds must have water polygons, not only a place label",a.map!!.queryRenderedFeatures(rect,"water").isNotEmpty())
                    assertTrue("No labels at $name",a.map!!.queryRenderedFeatures(rect,"road-labels","place-labels","park-labels").isNotEmpty())
                }
                device.executeShellCommand("screencap -p /sdcard/Download/ole-evidence/$name.png")
                if(layer=="trails") {
                    val latch=java.util.concurrent.CountDownLatch(1);var pathPixels=0
                    scenario.onActivity { a -> a.map!!.snapshot { bitmap ->
                        for(x in 0 until bitmap.width step 2) for(y in 0 until bitmap.height step 2) {
                            val c=bitmap.getPixel(x,y)
                            if(android.graphics.Color.red(c) in 145..240 && android.graphics.Color.green(c) in 0..60 && android.graphics.Color.blue(c) in 110..160) pathPixels++
                        }
                        latch.countDown()
                    } }
                    assertTrue(latch.await(20,java.util.concurrent.TimeUnit.SECONDS))
                    assertTrue("Trails must be visibly painted at $name ($pathPixels path pixels)",pathPixels>20)
                }
            }
            for(i in 0 until 4) device.swipe(250,500,700,500,25)
            evidence("expanded-all-regions-memory.txt",device.executeShellCommand("dumpsys meminfo ${context.packageName}"))
            evidence("expanded-installed-storage.txt",PackageStore(context).installed().joinToString("\n") { p ->
                "${p.id}: ${p.directory.walkTopDown().filter { it.isFile }.sumOf { it.length() }} bytes"
            })
            // Feed the real LocationManager test provider so GPS listener/recenter runs offline.
            device.executeShellCommand("pm grant ${context.packageName} android.permission.ACCESS_FINE_LOCATION")
            device.executeShellCommand("pm grant ${context.packageName} android.permission.ACCESS_COARSE_LOCATION")
            device.executeShellCommand("appops set ${context.packageName} android:mock_location allow")
            val locations=context.getSystemService(LocationManager::class.java)
            locations.addTestProvider(LocationManager.GPS_PROVIDER,false,true,false,false,true,true,true,1,1)
            locations.setTestProviderEnabled(LocationManager.GPS_PROVIDER,true)
            onView(withText("GPS")).perform(click())
            val location=Location(LocationManager.GPS_PROVIDER).apply { latitude=45.114;longitude= -122.932;accuracy=5f;time=System.currentTimeMillis();elapsedRealtimeNanos=SystemClock.elapsedRealtimeNanos() }
            locations.setTestProviderLocation(LocationManager.GPS_PROVIDER,location)
            Thread.sleep(2500)
            scenario.onActivity { a ->
                assertEquals(45.114,a.map!!.cameraPosition.target!!.latitude,0.002)
                assertTrue(a.map!!.queryRenderedFeatures(a.map!!.projection.toScreenLocation(LatLng(45.114,-122.932)),"gps-dot").isNotEmpty())
            }
            locations.removeTestProvider(LocationManager.GPS_PROVIDER)
            device.executeShellCommand("screencap -p /sdcard/Download/ole-evidence/gps-offline.png")
            PackageStore(context).importPackage(instrumentation.context.assets.open("test-packs/gervais-original-aerial.olepack"))
            scenario.recreate();waitReady(scenario)
            scenario.onActivity { a -> val p=a.region!!.packages.first { it.id=="gervais-original-parcels" }.manifest.getJSONObject("selection_test");a.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(p.getDouble("latitude"),p.getDouble("longitude")),18.0)) }
            onView(withText("Layers")).perform(click())
            onView(withText("Aerial")).perform(click())
            Thread.sleep(5000);waitReady(scenario)
            device.executeShellCommand("screencap -p /sdcard/Download/ole-evidence/optional-aerial.png")
            scenario.onActivity { a ->
                assertNotNull(a.map!!.style!!.getLayer("aerial-gervais-original-aerial"))
                val p=a.region!!.packages.first { it.id=="gervais-original-parcels" }.manifest.getJSONObject("selection_test")
                assertTrue("Optional aerial must retain parcel selection",a.selectParcel(LatLng(p.getDouble("latitude"),p.getDouble("longitude"))))
            }
            assertTrue(device.wait(Until.hasObject(By.text("Property details")),10000))
            onView(withText("Property details")).check(matches(isDisplayed()))
            device.executeShellCommand("screencap -p /sdcard/Download/ole-evidence/optional-aerial-parcel.png")
            device.pressBack()
        }
    }

    private fun archive(revision: Int=1,corrupt: Boolean=false,path: String="parcels.geojson",id: String="synthetic-import-test"): ByteArray {
        val data="""{"type":"FeatureCollection","features":[{"type":"Feature","properties":{"OBJECTID":1,"OWNERNAME":"Synthetic test","TAXLOT":"1"},"geometry":{"type":"Polygon","coordinates":[[[-123,45],[-122.99,45],[-122.99,45.01],[-123,45.01],[-123,45]]]}}]}""".toByteArray()
        val digest=MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        val m=JSONObject().put("schema_version",2).put("id",id).put("name","Synthetic import test").put("extracted_at","2026-01-01T00:00:00Z").put("revision",revision).put("kind","parcels").put("attribution","Synthetic test only").put("bbox",org.json.JSONArray("[-123,45,-122.99,45.01]")).put("parcel_count",1)
        val payload=mapOf(path to data,"source-record-hashes.json" to "{}".toByteArray(),"source-metadata.json" to "{}".toByteArray())
        val hashes=JSONObject()
        for((name,bytes) in payload) hashes.put(name,MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        if(corrupt) hashes.put(path,"0".repeat(64))
        m.put("sha256",hashes)
        val out=ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for((name,bytes) in payload+mapOf("manifest.json" to m.toString().toByteArray())) { z.putNextEntry(ZipEntry(name));z.write(bytes);z.closeEntry() }
        }
        return out.toByteArray()
    }
    @Test fun rejectUnsafePackagesAndKeepPreviousVersion() {
        val store=PackageStore(context)
        store.importPackage(ByteArrayInputStream(archive()))
        val first=store.installed().first { it.id=="synthetic-import-test" }.directory
        for(bytes in listOf(archive(2,true),archive(2,path="../parcels.geojson"),"not a zip".toByteArray())) {
            try { store.importPackage(ByteArrayInputStream(bytes));fail("Unsafe package accepted") } catch(expected: Exception) { assertTrue("Unexpected rejection failure",expected is IllegalArgumentException || expected is java.util.zip.ZipException) }
            assertEquals(first,store.installed().first { it.id=="synthetic-import-test" }.directory)
        }
        store.importPackage(ByteArrayInputStream(archive(2)))
        try { store.importPackage(ByteArrayInputStream(archive(1)));fail("Downgrade accepted") } catch(expected: IllegalArgumentException) { }
        store.rollback("synthetic-import-test")
        assertEquals(first,store.installed().first { it.id=="synthetic-import-test" }.directory)
        store.importPackage(ByteArrayInputStream(archive(id="synthetic-import-test-child")))
        store.remove("synthetic-import-test")
        assertTrue("Deleting a parent ID must preserve a different prefixed ID",store.installed().any { it.id=="synthetic-import-test-child" })
        store.setEnabled("synthetic-import-test-child",false)
        if(store.installed().any { it.id=="willamette-silver-outdoors" }) {
            try { store.setEnabled("willamette-silver-outdoors",false);fail("Last vector basemap disabled") } catch(expected: IllegalArgumentException) { }
            assertTrue(store.installed().first { it.id=="willamette-silver-outdoors" }.enabled)
        }
    }
}

package org.oregonlandexplorer

import android.graphics.RectF
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.http.HttpResponder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asinh
import kotlin.math.tan

@RunWith(AndroidJUnit4::class)
class OfflineNavigationReliabilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    @Test fun snowOffline() {
        offline()
        val file = java.io.File(context.filesDir,"snodas.bin")
        require(!file.exists())
        val prefs=context.getSharedPreferences("map-display",0)
        try {
            java.io.DataOutputStream(file.outputStream().buffered()).use { out ->
                out.writeLong(20810)
                repeat(Snow.width*Snow.height) { out.writeShort(2000) }
            }
            prefs.edit().putBoolean("snow",true).commit()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                await("snow style") { scenario.read { it.ready && it.map!!.style?.getLayer("snow") != null } }
                for(z in listOf(6.0,15.0)) {
                    scenario.onActivity { it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(45.37,-121.7),z)) }
                    await("snow pixel at $z") {
                        val bmp=instrumentation.uiAutomation.takeScreenshot() ?: return@await false
                        val p=bmp.getPixel(bmp.width/2,bmp.height/2)
                        bmp.recycle()
                        android.graphics.Color.red(p)>android.graphics.Color.green(p)+45
                    }
                }
            }
        } finally {
            prefs.edit().remove("snow").commit()
            file.delete()
            Snow.current=null
        }
    }

    @Test fun requestBurstKeepsAllActiveTiles() {
        offline()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            await("map style") { scenario.read { it.ready && it.mapReadyMs > 0 } }
            val source = scenario.read {
                JSONObject(it.region!!.style()).getJSONObject("sources").getJSONObject("outdoors")
            }
            val zoom = source.getInt("maxzoom")
            val world = (1 shl zoom).toDouble()
            val x = ((-122.898 + 180) / 360 * world).toInt()
            val y = ((1 - asinh(tan(Math.toRadians(45.109))) / PI) / 2 * world).toInt()
            val url = source.getJSONArray("tiles").getString(0)
                .replace("{z}", zoom.toString()).replace("{x}", x.toString()).replace("{y}", y.toString())
            val workersBusy = CountDownLatch(2)
            val release = CountDownLatch(1)
            val finished = CountDownLatch(162)
            val successes = AtomicInteger()
            val failures = AtomicInteger()
            val reply = object : HttpResponder {
                override fun onResponse(code: Int, tag: String?, modified: String?, cache: String?,
                                        expires: String?, retry: String?, reset: String?, body: ByteArray) {
                    workersBusy.countDown()
                    release.await(12, TimeUnit.SECONDS)
                    if (code == 200 && body.isNotEmpty()) successes.incrementAndGet() else failures.incrementAndGet()
                    finished.countDown()
                }
                override fun handleFailure(type: Int, message: String) {
                    failures.incrementAndGet()
                    finished.countDown()
                }
            }
            fun request() = MapLibre.getModuleProvider().createHttpRequest()
                .executeRequest(reply, 0L, url, null, null, null, false)
            try {
                repeat(2) { request() }
                assertTrue("Tile workers did not reach the controlled workload", workersBusy.await(10, TimeUnit.SECONDS))
                repeat(160) { request() }
            } finally {
                release.countDown()
            }
            assertTrue("Tile requests did not drain", finished.await(20, TimeUnit.SECONDS))
            assertEquals("Rejected or empty tile responses", 0, failures.get())
            assertEquals(162, successes.get())
        }
    }

    @Test fun sustainedOutdoorNavigation() {
        offline()
        shell("pm grant ${context.packageName} android.permission.ACCESS_FINE_LOCATION")
        shell("pm grant ${context.packageName} android.permission.ACCESS_COARSE_LOCATION")
        shell("appops set ${context.packageName} android:mock_location allow")
        val locations = context.getSystemService(LocationManager::class.java)
        locations.addTestProvider(LocationManager.GPS_PROVIDER, false, true, false, false,
            true, true, true, 1, 1)
        try {
            locations.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)
            locations.setTestProviderLocation(LocationManager.GPS_PROVIDER,Location(LocationManager.GPS_PROVIDER).apply {
                latitude=45.108
                longitude=-122.897
                accuracy=8f
                time=System.currentTimeMillis()
                elapsedRealtimeNanos=SystemClock.elapsedRealtimeNanos()
            })
            context.resources.openRawResource(R.raw.snow_backup).use { input ->
                Snow.installCompact(input,java.io.File(context.filesDir,"snodas.bin")) {}
            }
            context.getSharedPreferences("map-display",0).edit().putBoolean("snow",true).commit()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                await("initial offline map") { scenario.read { it.ready && it.mapReadyMs > 0 } }
                await("fresh GPS startup") { scenario.read {
                    val camera=it.map!!.cameraPosition
                    abs(camera.target!!.latitude-45.108)<.001 && abs(camera.zoom-11.0)<.01
                } }
                assertTrue(scenario.read { it.map!!.style!!.getLayer("snow")!=null })
                val selection = scenario.read { activity ->
                    activity.region!!.manifest.getJSONObject("selection_test").let {
                        LatLng(it.getDouble("latitude"), it.getDouble("longitude"))
                    }
                }
                val owner = scenario.read { activity ->
                    activity.region!!.select(selection.latitude, selection.longitude)
                        .first().getStringProperty("OWNERNAME")
                }
                assertFalse("Fixture must contain an assessor owner", owner.isNullOrBlank())
                fun fix(point: LatLng) {
                    locations.setTestProviderLocation(LocationManager.GPS_PROVIDER,
                        Location(LocationManager.GPS_PROVIDER).apply {
                            latitude = point.latitude
                            longitude = point.longitude
                            accuracy = 5f
                            time = System.currentTimeMillis()
                            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                        })
                }
                fun move(point: LatLng, zoom: Double = 16.0) =
                    scenario.onActivity { it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(point, zoom)) }
                fun geography() = scenario.read {
                    val viewport = RectF(0f, 0f, it.mapView.width.toFloat(), it.mapView.height.toFloat())
                    it.map!!.queryRenderedFeatures(viewport, "land", "roads", "buildings", "water").isNotEmpty()
                }
                fun checkMap(label: String) = await(label) { geography() }
                fun screenColors(): Int {
                    val viewport = scenario.read {
                        val position = IntArray(2)
                        it.mapView.getLocationOnScreen(position)
                        RectF(position[0].toFloat(), position[1].toFloat(),
                            (position[0] + it.mapView.width).toFloat(),
                            (position[1] + it.mapView.height).toFloat())
                    }
                    val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return 0
                    try {
                        val samples = HashSet<Int>()
                        val left = (viewport.left + viewport.width() / 8).toInt()
                        val right = (viewport.right - viewport.width() / 8).toInt()
                        val top = (viewport.top + viewport.height() / 5).toInt()
                        val bottom = (viewport.top + viewport.height() / 2).toInt()
                        for (x in left.coerceAtLeast(0) until right.coerceAtMost(bitmap.width) step 2) {
                            for (y in top.coerceAtLeast(0) until bottom.coerceAtMost(bitmap.height) step 2) {
                                samples.add(bitmap.getPixel(x, y))
                            }
                        }
                        return samples.size
                    } finally {
                        bitmap.recycle()
                    }
                }
                fun inspect() {
                    move(selection)
                    await("parcel linework") {
                        scenario.read {
                            val viewport = RectF(0f, 0f, it.mapView.width.toFloat(), it.mapView.height.toFloat())
                            val layers = it.region!!.parcelLayerIds.filter { id -> id.startsWith("parcel-line") }
                            it.map!!.queryRenderedFeatures(viewport, *layers.toTypedArray()).isNotEmpty()
                        }
                    }
                    scenario.onActivity { assertTrue(it.selectParcel(selection)) }
                    assertTrue("Parcel inspector did not open", device.wait(Until.hasObject(By.text("Property details")), 10_000))
                    val ownerText = By.textContains(owner!!)
                    if (!device.hasObject(ownerText)) device.findObject(By.desc("Expand property details"))?.click()
                    assertTrue("Existing assessor ownership did not display",
                        device.wait(Until.hasObject(ownerText), 5_000))
                }

                move(selection)
                fix(selection)
                await("GPS marker rendered") {
                    scenario.read {
                        val pixel = it.map!!.projection.toScreenLocation(selection)
                        it.map!!.queryRenderedFeatures(pixel, "gps-dot").isNotEmpty()
                    }
                }
                inspect()
                val camera = scenario.read { it.map!!.cameraPosition }
                // The parcel inspector stays open while location updates continue with no input.
                repeat(15) { step ->
                    fix(LatLng(selection.latitude + (step + 1) * 0.00004, selection.longitude))
                    Thread.sleep(2_100)
                }
                assertEquals("Ordinary GPS fixes moved the camera", camera, scenario.read { it.map!!.cameraPosition })
                assertTrue(device.hasObject(By.text("Property details")))
                checkMap("map after idle GPS updates with parcel open")
                device.pressBack()

                repeat(40) { step ->
                    val point = LatLng(45.105 + step * 0.00016, -122.914 + step * 0.00046)
                    fix(point)
                    if (step % 4 == 0) {
                        move(point, if (step % 8 == 0) 16.0 else 17.5)
                        checkMap("local geography at route checkpoint $step")
                    }
                    if (step == 12) scenario.onActivity { it.onTrimMemory(10) }
                    if (step == 20) {
                        val town = LatLng(45.108, -122.896)
                        move(town)
                        var before = 0
                        await("painted town map before sleep") {
                            before = screenColors()
                            before > 12
                        }
                        val wakeCamera = scenario.read { it.map!!.cameraPosition }
                        device.sleep()
                        Thread.sleep(3_000)
                        device.wakeUp()
                        shell("wm dismiss-keyguard")
                        await("screen wake") { scenario.state == Lifecycle.State.RESUMED }
                        assertTrue(device.wait(Until.hasObject(By.text("Layers")), 10_000))
                        checkMap("map after screen wake")
                        var after = 0
                        try {
                            await("composited map pixels at the same viewport after screen wake") {
                                after = screenColors()
                                after >= maxOf(8, before / 2)
                            }
                        } finally {
                            println("Screen wake sampled colors before=$before after=$after")
                        }
                        assertEquals(wakeCamera, scenario.read { it.map!!.cameraPosition })
                    }
                    if (step == 28) {
                        scenario.moveToState(Lifecycle.State.CREATED)
                        Thread.sleep(2_000)
                        scenario.moveToState(Lifecycle.State.RESUMED)
                        checkMap("map after activity stop/start")
                    }
                    Thread.sleep(2_100)
                }
                inspect()
                checkMap("map after route and final ownership selection")
                fix(selection)
                await("GPS marker after navigation") {
                    scenario.read {
                        val view = RectF(0f, 0f, it.mapView.width.toFloat(), it.mapView.height.toFloat())
                        it.map!!.queryRenderedFeatures(view, "gps-dot").isNotEmpty()
                    }
                }
                println("Offline route passed: 55 movement fixes, 10 viewport checkpoints, GPS idle, screen sleep/wake, activity stop/start and memory trim.")
                device.pressBack()
                move(LatLng(45.109, -122.9), 16.5)
                scenario.recreate()
                await("map after activity recreation") { scenario.read { it.ready && it.mapReadyMs > 0 } }
                assertEquals("Activity recreation lost the working map zoom", 16.5,
                    scenario.read { it.map!!.cameraPosition.zoom }, 0.01)
                checkMap("map after activity recreation")
            }
        } finally {
            locations.removeTestProvider(LocationManager.GPS_PROVIDER)
        }
    }

    private fun offline() {
        shell("cmd connectivity airplane-mode enable")
        shell("svc wifi disable")
        shell("svc data disable")
        assertEquals("1", shell("settings get global airplane_mode_on").trim())
    }

    private fun shell(command: String) = device.executeShellCommand(command)

    private fun await(label: String, predicate: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < until) {
            if (predicate()) return
            Thread.sleep(200)
        }
        fail("Timed out waiting for $label")
    }

    private fun <T : Any> ActivityScenario<MainActivity>.read(callback: (MainActivity) -> T): T {
        var result: T? = null
        onActivity { result = callback(it) }
        return checkNotNull(result)
    }
}

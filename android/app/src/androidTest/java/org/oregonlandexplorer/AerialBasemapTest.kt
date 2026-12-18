package org.oregonlandexplorer

import android.graphics.Bitmap
import android.location.Location
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.hamcrest.Matchers.containsString
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.style.layers.Property
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class AerialBasemapTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    @Test fun switchAerialOfflineAfterUpgrade() {
        val store = PackageStore(context)
        val installedBefore = store.installed().associate { it.id to it.directory }
        assertTrue(installedBefore.containsKey("gervais-original-parcels"))
        device.executeShellCommand("cmd connectivity airplane-mode enable")
        device.executeShellCommand("svc wifi disable")
        device.executeShellCommand("svc data disable")
        assertEquals("1", device.executeShellCommand("settings get global airplane_mode_on").trim())
        val aerial = instrumentation.context.assets.open("aerial-acceptance.olepack").use { store.importPackage(it) }
        val better = instrumentation.context.assets.open("aerial-detail.olepack").use { store.importPackage(it) }
        val layer = "aerial-${aerial.id}"
        val detailLayer = "aerial-${better.id}"
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitForMap(scenario)
                val installed = Region(context)
                val point = installed.manifest.getJSONObject("selection_test").let {
                    LatLng(it.getDouble("latitude"), it.getDouble("longitude"))
                }
                assertNotNull(installed.aerialStartsAtZoom(point.latitude, point.longitude))
                assertEquals(17, aerial.manifest.getInt("maxzoom"))
                assertEquals(19, better.manifest.getInt("maxzoom"))
                val overlap = LatLng(45.113, -122.907)
                assertTrue(aerial.contains(overlap.latitude, overlap.longitude))
                assertTrue(better.contains(overlap.latitude, overlap.longitude))
                assertFalse(better.contains(point.latitude, point.longitude))
                scenario.onActivity {
                    it.map!!.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder()
                        .target(point).zoom(20.0).bearing(32.0).tilt(20.0).build()))
                    it.onLocationChanged(Location("test").apply {
                        latitude = point.latitude
                        longitude = point.longitude
                        accuracy = 8f
                    })
                    assertTrue(it.selectParcel(point))
                }
                assertTrue(device.wait(Until.hasObject(By.text("Property details")), 10_000))
                onView(withText("Property details")).check(matches(isDisplayed()))
                val before = snapshot(scenario)
                lateinit var camera: CameraPosition
                lateinit var style: org.maplibre.android.maps.Style
                scenario.onActivity {
                    camera = it.map!!.cameraPosition
                    style = it.map!!.style!!
                    assertEquals(Property.NONE, style.getLayer(layer)!!.visibility.value)
                }

                onView(withText("Layers")).perform(click())
                onView(withText("Aerial")).perform(click())
                onView(withText("Property details")).check(matches(isDisplayed()))
                scenario.onActivity {
                    assertSame(style, it.map!!.style)
                    assertEquals(camera, it.map!!.cameraPosition)
                    assertEquals(20.0, camera.zoom, 0.001)
                    assertEquals(Property.VISIBLE, style.getLayer(layer)!!.visibility.value)
                    assertEquals(Property.VISIBLE, style.getLayer(detailLayer)!!.visibility.value)
                    val layers = style.layers.map { current -> current.id }
                    assertTrue(layers.indexOf(layer) < layers.indexOf(detailLayer))
                    assertTrue(layers.indexOf(detailLayer) < layers.indexOf("parcel-line"))
                    val screen = it.map!!.projection.toScreenLocation(point)
                    assertTrue(it.map!!.queryRenderedFeatures(screen, "selected-point").isNotEmpty())
                    assertTrue(it.map!!.queryRenderedFeatures(screen, "gps-dot").isNotEmpty())
                }
                val after = snapshot(scenario)
                val changedPixels = (30 until minOf(before.width, after.width) step 8).sumOf { x ->
                    (75 until minOf(before.height, after.height) / 2 step 8).count { y ->
                        before.getPixel(x, y) != after.getPixel(x, y)
                    }
                }
                assertTrue("Expected visible imagery in the offline map, changed pixels: $changedPixels", changedPixels > 100)
                before.recycle()
                after.recycle()

                scenario.recreate()
                waitForMap(scenario)
                scenario.onActivity {
                    assertEquals(Property.VISIBLE, it.map!!.style!!.getLayer(layer)!!.visibility.value)
                    it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(44.84, -123.24), 14.0))
                }
                onView(withText(containsString("No aerial coverage at map center"))).check(matches(isDisplayed()))
                onView(withText("Layers")).perform(click())
                onView(withText("Outdoor")).perform(click())
                scenario.onActivity {
                    assertEquals(Property.NONE, it.map!!.style!!.getLayer(layer)!!.visibility.value)
                }
            }
        } finally {
            store.remove(better.id)
            store.remove(aerial.id)
        }
        assertEquals(installedBefore, store.installed().associate { it.id to it.directory })
    }

    private fun waitForMap(scenario: ActivityScenario<MainActivity>) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (System.nanoTime() < deadline) {
            var ready = false
            scenario.onActivity { ready = it.ready && it.mapReadyMs > 0 }
            if (ready) return
            Thread.sleep(150)
        }
        fail("Offline map failed to start")
    }

    private fun snapshot(scenario: ActivityScenario<MainActivity>): Bitmap {
        Thread.sleep(2500)
        val latch = CountDownLatch(1)
        lateinit var image: Bitmap
        scenario.onActivity { activity ->
            activity.map!!.snapshot { bitmap ->
                image = bitmap
                latch.countDown()
            }
        }
        assertTrue("Timed out taking a map snapshot", latch.await(20, TimeUnit.SECONDS))
        return image
    }
}

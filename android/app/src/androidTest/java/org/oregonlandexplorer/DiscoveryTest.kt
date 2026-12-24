package org.oregonlandexplorer

import android.os.SystemClock
import android.graphics.RectF
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.junit.Test
import org.junit.Assert.*
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import java.io.File

class DiscoveryTest {
    val inst=InstrumentationRegistry.getInstrumentation()
    val context=inst.targetContext
    val device=UiDevice.getInstance(inst)
    fun waitFor(test:()->Boolean) {
        repeat(120) { if(test())return;SystemClock.sleep(200) }
        fail("Timed out")
    }
    @Test fun comparison() {
        val updated=context.packageManager.getPackageInfo(context.packageName,0).longVersionCode>=24
        assertEquals("1",device.executeShellCommand("settings get global airplane_mode_on").trim())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitFor {
                var ok=false
                scenario.onActivity { ok=it.ready && it.mapReadyMs>0 }
                ok
            }
            if(updated) scenario.onActivity {
                val v=it.map!!.projection.visibleRegion.latLngBounds
                assertTrue(v.contains(LatLng(44.0,-124.5)) && v.contains(LatLng(44.0,-116.8)))
            }
            for((name,lat,lon,z) in listOf(
                listOf("salem","44.95","-123.01","8.5"),
                listOf("coast","44.64","-124.04","8"),
                listOf("gervais","45.108","-122.897","12"),
                listOf("falls","44.884","-122.645","11"),
                listOf("hood","45.37","-121.70","8.4"))) {
                scenario.onActivity { it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat.toDouble(),lon.toDouble()),z.toDouble())) }
                SystemClock.sleep(3000)
                val bmp=inst.uiAutomation.takeScreenshot()!!
                File(context.filesDir,"$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
                bmp.recycle()
                if(updated) scenario.onActivity {
                    val rect=RectF(0f,0f,it.mapView.width.toFloat(),it.mapView.height.toFloat())
                    val hits=it.map!!.queryRenderedFeatures(rect,"oregon-city-labels","park-labels","place-labels")
                    android.util.Log.i("Discovery","$name: "+hits.map { f->f.getStringProperty("name") }.take(12))
                    if(name=="salem") assertTrue(hits.any { f->f.getStringProperty("name")=="Salem" })
                }
            }
        }
    }
    @Test fun search() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var installed:Region?=null
            waitFor {
                scenario.onActivity { if(it.ready) installed=it.region }
                installed!=null
            }
            for(term in listOf("Silver Falls State Park","Abiqua Falls","Willamette Mission State Park","Champoeg State Heritage Area","St. Louis Ponds","Cochran Pond","Mary's Peak","Detroit Lake","Mount Hood","McDonald-Dunn Research Forest","silvr fal","astor","Bend")) {
                val hits=installed!!.discovery.search(term)
                android.util.Log.i("Discovery","$term -> "+hits.firstOrNull())
                assertTrue(term,hits.isNotEmpty())
            }
            device.findObject(By.text("Search")).click()
            device.wait(Until.findObject(By.clazz("android.widget.EditText")),5000).text="Cochran Pond"
            device.wait(Until.findObject(By.textStartsWith("Cochran Pond\n")),6000).click()
            SystemClock.sleep(1200)
            scenario.onActivity {
                val pos=it.map!!.cameraPosition
                assertEquals(45.7056,pos.target!!.latitude,.005)
                assertEquals(8.6,pos.zoom,.01)
            }
            android.util.Log.i("Discovery","PSS KB "+android.os.Debug.getPss())
        }
    }
}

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
        val updated=context.packageManager.getPackageInfo(context.packageName,0).longVersionCode>=25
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
                listOf("stayton","44.803","-122.795","10.6"),
                listOf("scio","44.71","-122.845","10.5"),
                listOf("jordan","44.748","-122.736","10.5"),
                listOf("detail","44.745376","-122.747","14.5"),
                listOf("woodburn","45.144","-122.855","11"),
                listOf("corvallis","44.565","-123.262","8.6"),
                listOf("falls","44.884","-122.645","11"),
                listOf("detroit","44.745","-122.145","9.7"),
                listOf("mission","45.078","-123.049","11"),
                listOf("champoeg","45.252","-122.876","10.5"))) {
                scenario.onActivity { it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat.toDouble(),lon.toDouble()),z.toDouble())) }
                SystemClock.sleep(1900)
                val bmp=inst.uiAutomation.takeScreenshot()!!
                File(context.filesDir,"$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
                bmp.recycle()
                if(updated) scenario.onActivity {
                    val hits=it.labels.displayed
                    android.util.Log.i("Discovery","$name: "+hits.take(12))
                    val county=it.region!!.centerCounty(lat.toDouble(),lon.toDouble())
                    android.util.Log.i("Discovery","center $name $county")
                    if(name in listOf("stayton","scio","jordan")) assertFalse(hits.any { n -> n.endsWith("Reservoir") })
                    if(name=="woodburn") assertEquals("Marion",county)
                    if(name=="scio") assertEquals("Linn",county)
                    if(name=="corvallis") assertEquals("Benton",county)
                    if(name=="detail") assertTrue("Ziebart Reservoir" in hits)
                    if(name=="champoeg") assertTrue("Champoeg State Heritage Area" in hits)
                    if(name=="falls") assertTrue(hits.any { n -> "Falls" in n })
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
            for(n in listOf("Alder Creek","Kinsey","Dozler","Ziebart","Hafco","Rogers Mountain Ranch")) {
                val results=installed!!.discovery.search("$n Reservoir")
                assertTrue(results.any { it.name=="$n Reservoir" && !it.recreation && it.displayZoom>=14 })
            }
            for(n in listOf("Silver Falls State Park","Willamette Mission State Park","Champoeg State Heritage Area","Detroit Lake")) {
                assertTrue(n,installed!!.discovery.search(n).first().recreation)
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

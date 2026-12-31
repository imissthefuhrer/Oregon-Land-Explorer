package org.oregonlandexplorer

import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.junit.Test
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import java.io.File

class NearbyTest {
    @Test fun discoveryBack() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val device=UiDevice.getInstance(inst)
        val origin=LatLng(45.07841,-123.04947)
        val latest=LatLng(44.95355,-124.01788)
        val wait=DiscoveryTest()
        fun gps(point:LatLng,age:Long=0)=android.location.Location("gps").apply {
            latitude=point.latitude
            longitude=point.longitude
            accuracy=8f
            elapsedRealtimeNanos=SystemClock.elapsedRealtimeNanos()-age*1000000000L
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            wait.waitFor {
                var ready=false
                scenario.onActivity { ready=it.ready && it.mapReadyMs>0 }
                ready
            }
            for(fresh in listOf(false,true)) {
                scenario.onActivity {
                    it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(origin,12.5))
                    it.onLocationChanged(gps(origin,if(fresh) 1L else 180L))
                }
                fun tap(selector:BySelector) {
                    checkNotNull(device.wait(Until.findObject(selector),12000)) { selector }.click()
                }
                tap(By.text("Search"))
                tap(By.text("Nearby Discovery"))
                tap(By.textContains("Est. seclusion"))
                wait.waitFor {
                    var selected=false
                    scenario.onActivity { selected=it.labels.selected!=null }
                    selected
                }
                scenario.onActivity {
                    it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(45.2,-123.1),16.0))
                    if(fresh) it.onLocationChanged(gps(latest))
                }
                device.pressBack()
                wait.waitFor {
                    var restored=false
                    scenario.onActivity {
                        val camera=it.map!!.cameraPosition
                        restored=it.labels.selected==null && kotlin.math.abs(camera.zoom-12.5)<.01 &&
                            camera.target!!.distanceTo(if(fresh) latest else origin)<5
                    }
                    restored
                }
                check(device.wait(Until.hasObject(By.text("Search")),5000))
                check(!device.hasObject(By.text("Nearby Discovery")))
                Log.i("Discovery","Back restored zoom and map, fresh GPS=$fresh")
            }
        }
    }

    @Test fun offline() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val context=inst.targetContext
        val device=UiDevice.getInstance(inst)
        val center=LatLng(45.07841,-123.04947)
        check(PackageStore(context).installed().any { it.id=="test-coffee" && it.enabled })
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            DiscoveryTest().waitFor {
                var ready=false
                scenario.onActivity { ready=it.ready && it.mapReadyMs>0 }
                ready
            }
            lateinit var region:Region
            scenario.onActivity {
                region=it.region!!
                it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(center,13.0))
            }
            for(radius in listOf(2,5,10,25,50)) {
                val start=SystemClock.elapsedRealtime()
                val rows=Nearby.search(context,region,center,radius,true,true,false)
                Log.i("Discovery","Nearby radius=$radius count=${rows.size} elapsedMs=${SystemClock.elapsedRealtime()-start}")
                check(rows.isNotEmpty() && rows.all { it.site.miles<=radius && it.access.isNotEmpty() && it.ownership.isNotEmpty() })
                check(rows.zipWithNext().all { (a,b)->a.site.score>=b.site.score })
                if(radius==2) check(rows.any { it.site.mapped } && rows.any { !it.site.mapped })
            }
            val restricted=Nearby.search(context,region,center,10,true,true,true)
            check(restricted.isNotEmpty() && restricted.all { it.site.documented })
            val inferred=Nearby.search(context,region,center,10,false,true,false)
            check(inferred.isNotEmpty() && inferred.all { !it.site.mapped && !it.site.documented })
            fun tap(label:String) {
                checkNotNull(device.wait(Until.findObject(By.text(label)),10000)) { label }.click()
            }
            tap("Search")
            tap("Nearby Discovery")
            val row=checkNotNull(device.wait(Until.findObject(By.textContains("Est. seclusion")),15000))
            SystemClock.sleep(1300)
            device.waitForIdle()
            val bmp=inst.uiAutomation.takeScreenshot()!!
            File(context.filesDir,"nearby.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
            bmp.recycle()
            row.click()
            DiscoveryTest().waitFor {
                var selected=false
                scenario.onActivity { selected=it.labels.selected!=null }
                selected
            }
        }
    }
}

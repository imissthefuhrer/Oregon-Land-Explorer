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

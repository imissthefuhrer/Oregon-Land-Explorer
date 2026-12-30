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
    private fun snap(name:String) {
        SystemClock.sleep(900)
        val bmp=inst.uiAutomation.takeScreenshot()!!
        File(context.filesDir,"$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
        bmp.recycle()
    }
    @Test fun installCoffee() {
        PackageStore(context).installBundled()
        // AndroidTest only. Existing North Willamette OSM tiles at z14, no ownership data.
        inst.context.assets.open("coffee.olepack").use { PackageStore(context).importPackage(it) }
        context.resources.openRawResource(R.raw.snow_backup).use {
            Snow.installCompact(it,File(context.filesDir,"snodas.bin")) {}
        }
    }
    @Test fun textures() {
        check(PackageStore(context).installed().any { it.id=="test-coffee" && it.enabled })
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitFor {
                var ready=false
                scenario.onActivity { ready=it.ready && it.mapReadyMs>0 }
                ready
            }
            fun tap(label:String) {
                checkNotNull(device.wait(Until.findObject(By.text(label)),5000)) { label }.click()
                SystemClock.sleep(500)
            }
            fun move(y:Double,x:Double,z:Double) {
                scenario.onActivity { it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(y,x),z)) }
                SystemClock.sleep(1600)
            }
            move(45.325,-122.7896,14.6)
            snap("coffee")
            move(45.077,-123.042,13.5)
            snap("farms")
            move(44.875,-122.63744,14.6)
            snap("forest")
            tap("Layers")
            tap("Map legend")
            snap("legend")
            check(device.scrollableLandKey())
            snap("cover")
            device.pressBack()
            SystemClock.sleep(500)
            tap("Layers")
            tap("Snow depth")
            device.pressBack()
            move(45.34,-121.71,13.5)
            snap("snow")
        }
    }
    private fun UiDevice.scrollableLandKey():Boolean =
        UiScrollable(UiSelector().scrollable(true)).scrollIntoView(UiSelector().text("Wetland"))
    @Test fun baselineLegend() {
        context.resources.openRawResource(R.raw.snow_backup).use {
            Snow.installCompact(it,File(context.filesDir,"snodas.bin")) {}
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitFor {
                var ready=false
                scenario.onActivity { ready=it.ready && it.mapReadyMs>0 }
                ready
            }
            fun tap(label:String) {
                device.wait(Until.findObject(By.text(label)),5000).click()
                SystemClock.sleep(500)
            }
            scenario.onActivity { it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(45.34,-121.71),13.5)) }
            tap("Layers")
            tap("Map legend")
            snap("before-legend")
            device.pressBack()
            SystemClock.sleep(500)
            tap("Snow depth")
            device.pressBack()
            SystemClock.sleep(1200)
            snap("before-snowpaths")
            tap("Layers")
            tap("Snow depth")
            device.pressBack()
        }
    }
    @Test fun compact() {
        context.resources.openRawResource(R.raw.snow_backup).use { Snow.installCompact(it,File(context.filesDir,"snodas.bin")) {} }
        context.assets.open("packs/gervais-original-parcels.olepack").use { PackageStore(context).importPackage(it) }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitFor {
                var ok=false
                scenario.onActivity { ok=it.ready && it.mapReadyMs>0 }
                ok
            }
            fun tap(label:String) {
                checkNotNull(device.wait(Until.findObject(By.text(label)),5000)) { label }.click()
                SystemClock.sleep(400)
            }
            fun move(y:Double,x:Double,z:Double) {
                scenario.onActivity { it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(y,x),z)) }
                SystemClock.sleep(1200)
            }
            move(45.144,-122.855,11.0)
            snap("main")
            device.swipe(105,300,180,285,15)
            SystemClock.sleep(600)
            scenario.onActivity { assertTrue(it.map!!.cameraPosition.target!!.longitude != -122.855) }
            tap("Offline maps")
            snap("maps")
            tap("Map coverage")
            snap("coverage")
            device.pressBack()
            tap("Layers")
            var camera:org.maplibre.android.camera.CameraPosition?=null
            scenario.onActivity { camera=it.map!!.cameraPosition }
            tap("Map legend")
            check(device.wait(Until.hasObject(By.text("Roads and trails")),5000))
            snap("legend")
            repeat(5) {
                device.swipe(180,device.displayHeight*3/4,180,device.displayHeight/5,22)
                snap("legend$it")
            }
            device.pressBack()
            SystemClock.sleep(500)
            scenario.onActivity { assertEquals(camera,it.map!!.cameraPosition) }
            move(45.108,-122.897,16.0)
            snap("overlays-on")
            tap("Layers")
            tap("Parcel boundaries")
            tap("Public land")
            device.pressBack()
            snap("overlays-off")
            tap("Layers")
            tap("Parcel boundaries")
            tap("Public land")
            tap("Outdoor")
            tap("Snow depth")
            snap("layers")
            device.swipe(180,475,180,165,20)
            snap("snow-scale")
            device.pressBack()
            move(45.34,-121.71,13.5)
            snap("snowpaths")
            // Same grid and camera as before upgrade. Stale v1 tiles would still fill the viewport pink.
            val snowShot=android.graphics.BitmapFactory.decodeFile(File(context.filesDir,"snowpaths.png").path)
            val sample=snowShot.getPixel(snowShot.width/4,snowShot.height/2)
            snowShot.recycle()
            assertTrue("Expected blue deep snow, got ${Integer.toHexString(sample)}",
                android.graphics.Color.blue(sample)>android.graphics.Color.red(sample)+15)
            move(45.37,-121.70,11.0)
            device.click(device.displayWidth/2,device.displayHeight/2)
            check(device.wait(Until.hasObject(By.textStartsWith("Modeled snow")),6000))
            snap("snow")
            device.pressBack()
            move(45.108,-122.897,16.0)
            scenario.onActivity {
                val p=it.region!!.manifest.getJSONObject("selection_test")
                it.selectParcel(LatLng(p.getDouble("latitude"),p.getDouble("longitude")))
            }
            check(device.wait(Until.hasObject(By.text("Property details")),6000))
            SystemClock.sleep(500)
            device.findObject(By.desc("Collapse property details"))?.click()
            snap("property")
            device.pressBack()
            tap("Search")
            snap("search")
            device.wait(Until.findObject(By.clazz("android.widget.EditText")),5000).text="Silver Falls State"
            snap("results")
            check(device.wait(Until.hasObject(By.textStartsWith("Silver Falls State Park")),6000))
            device.findObject(By.textStartsWith("Silver Falls State Park")).click()
            tap("Search")
            check(device.wait(Until.hasObject(By.textStartsWith("Silver Falls State Park")),5000))
            tap("Back to map")
            tap("Fit Oregon")
            snap("oregon")
        }
    }
    @Test fun large() {
        ActivityScenario.launch(MainActivity::class.java).use {
            check(device.wait(Until.hasObject(By.text("Layers")),10000))
            SystemClock.sleep(2300)
            snap("large")
            device.findObject(By.text("Layers")).click()
            snap("large-layers")
            device.wait(Until.findObject(By.text("Map legend")),5000).click()
            snap("large-legend")
            repeat(10) { device.swipe(180,device.displayHeight*3/4,180,device.displayHeight/5,20) }
            snap("large-end")
            device.pressBack()
            check(device.wait(Until.hasObject(By.text("Layers")),5000))
        }
    }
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
                listOf("salem","44.939","-123.039","16.5"),
                listOf("portland","45.519","-122.681","16"),
                listOf("lincoln","44.967","-124.014","16"),
                listOf("bend","44.056","-121.315","15"),
                listOf("beaverton","45.49","-122.8","16"),
                listOf("wallowa","45.27","-117.21","14"),
                listOf("hoodclose","45.34","-121.71","13.5"),
                listOf("silver","44.884","-122.645","14.7"),
                listOf("woodclose","45.15","-122.86","16"),
                listOf("forest","44.88444","-122.67179","15.4"),
                listOf("tracks","44.875","-122.63744","14.6"),
                listOf("ridge","44.885","-122.667","13.5"),
                listOf("table","44.9702","-122.31006","11.6"),
                listOf("rocks","44.955","-122.327","14.1"),
                listOf("canyon","44.879","-122.657","14.4"),
                listOf("island","45.078","-123.049","14.6"),
                listOf("agnes","44.9518","-124.016","15"),
                listOf("cochran","45.7056","-123.4162","13"),
                listOf("grand","45.127","-123.038","14"),
                listOf("molalla","45.29635","-122.7028","14"),
                listOf("bandon","43.12025","-124.41069","14"),
                listOf("hood","45.34","-121.71","12"),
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
                    if(name=="canyon" && context.packageManager.getPackageInfo(context.packageName,0).longVersionCode>=27) {
                        val shot=android.graphics.BitmapFactory.decodeFile(File(context.filesDir,"canyon.png").path)
                        var pink=0
                        for(y in 0 until shot.height) for(x in 0 until shot.width) {
                            val c=shot.getPixel(x,y)
                            if(android.graphics.Color.red(c)>160 && android.graphics.Color.green(c)<85 && android.graphics.Color.blue(c) in 100..175) pink++
                        }
                        shot.recycle()
                        assertTrue("Only $pink magenta map pixels",pink>200)
                    }
                    val hits=it.labels.displayed
                    android.util.Log.i("Discovery","$name: "+hits.take(12))
                    val county=it.region!!.centerCounty(lat.toDouble(),lon.toDouble())
                    android.util.Log.i("Discovery","center $name $county")
                    if(name in listOf("stayton","scio","jordan")) assertFalse(hits.any { n -> n.endsWith("Reservoir") })
                    if(context.packageManager.getPackageInfo(context.packageName,0).longVersionCode>=27) {
                        if(name=="table") assertTrue(hits.toString(),"Table Rock" in hits)
                        if(name=="rocks") assertTrue(hits.toString(),"Chicken Rock" in hits && "Rooster Rock" in hits)
                        if(name=="bandon") assertTrue(hits.toString(),"Port of Bandon Paddle Launch" in hits)
                    }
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

package org.oregonlandexplorer

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import java.io.File
import java.net.*
import org.junit.Test
import org.junit.Assert.*
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng

class LiveSnowTest {
    private val inst=InstrumentationRegistry.getInstrumentation()
    private val device=UiDevice.getInstance(inst)
    private val file=File(inst.targetContext.filesDir,"snodas.bin")

    private fun click(label:String) {
        val button=device.wait(Until.findObject(By.text(java.util.regex.Pattern.compile(label,2))),20000)
        checkNotNull(button) { "Missing $label" }.click()
    }

    @Test fun download() {
        assertFalse(file.exists())
        val original=ProxySelector.getDefault()
        ProxySelector.setDefault(object:ProxySelector() {
            override fun select(uri:URI):List<Proxy> {
                if(uri.host=="noaadata.apps.nsidc.org") throw UnknownHostException(uri.host)
                return listOf(Proxy.NO_PROXY)
            }
            override fun connectFailed(uri:URI,address:SocketAddress,error:java.io.IOException) {}
        })
        try {
        ActivityScenario.launch(MainActivity::class.java).use {
            click("Layers")
            click("Snow depth")
            click("Refresh snow data")
            val end=SystemClock.elapsedRealtime()+180000
            do {
                SystemClock.sleep(500)
            } while((Snow.busy.get() || Snow.message.isEmpty()) && SystemClock.elapsedRealtime()<end)
            assertTrue(Snow.message,file.exists())
            assertTrue(Snow.message,Snow.message.startsWith("Oregon SNODAS · GitHub"))
            val grid=Snow(file)
            android.util.Log.i("SnowRefresh","Saved ${grid.day} Hood ${grid.mm(45.37,-121.7)} mm")
            assertTrue(grid.mm(45.37,-121.7)>0)
        }
        } finally { ProxySelector.setDefault(original) }
    }

    @Test fun offline() {
        assertEquals("1",device.executeShellCommand("settings get global airplane_mode_on").trim())
        assertNull(Snow.current)
        val bytes=file.readBytes()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var ready=false
            for(i in 1..60) {
                scenario.onActivity { ready=it.ready && it.map?.style?.getLayer("snow")!=null }
                if(ready) break
                SystemClock.sleep(500)
            }
            assertTrue(ready)
            val grid=Snow.current!!
            assertTrue(grid.mm(45.37,-121.7)>1219)
            scenario.onActivity { it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(45.37,-121.7),14.0)) }
            var red=0
            for(i in 1..30) {
                SystemClock.sleep(500)
                val bmp=inst.uiAutomation.takeScreenshot() ?: continue
                red=0
                for(x in -50..50 step 5) for(y in -50..50 step 5) {
                    val p=bmp.getPixel(bmp.width/2+x,bmp.height/2+y)
                    if(android.graphics.Color.red(p)>android.graphics.Color.green(p)+45) red++
                }
                bmp.recycle()
                if(red>180) break
            }
            android.util.Log.i("SnowRefresh","Offline red snow pixels $red/441")
            assertTrue(red>180)
            click("Layers")
            click("Refresh snow data")
            SystemClock.sleep(1500)
            for(i in 1..60) {
                if(!Snow.busy.get()) break
                SystemClock.sleep(500)
            }
            assertTrue(Snow.message,Snow.message.contains("saved data retained"))
            assertArrayEquals(bytes,file.readBytes())
        }
    }
}

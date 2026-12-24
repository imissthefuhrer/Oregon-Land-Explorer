package org.oregonlandexplorer

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class ClackamasOwnershipTest {
    @Test fun inspectRegionalOwnersOffline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val input = File(context.filesDir, "acceptance")
        val store = PackageStore(context)
        assertEquals(17L, context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode)
        assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(android.Manifest.permission.INTERNET))
        File(input, "Clackamas-and-Oregon-Public-Lands.zip").inputStream().use {
            assertTrue(store.importDownload(it) >= 2)
        }
        val maps = store.installed().associate { it.id to PackageStore.sha(File(it.directory, "manifest.json")) }
        File(input, "clackamas-ownership-enrichment.olepack").inputStream().use {
            val pack = store.importPackage(it)
            assertEquals("clackamas-ownership-enrichment", pack.id)
            assertTrue(pack.manifest.getInt("owner_count") > 160000)
        }
        val region = Region(context)
        assertEquals(6, region.publicLandPackages.size)
        assertTrue(maps.all { (id, digest) ->
            val installed = region.packages.single { it.id == id }
            PackageStore.sha(File(installed.directory, "manifest.json")) == digest
        })
        val rows = JSONArray(File(input, "clackamas-cases.json").readText())
        assertEquals(3, rows.length())
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val lat = row.getDouble("lat")
            val lon = row.getDouble("lon")
            val hit = region.select(lat, lon).single { it.field("parcel_key") == row.getString("key") }
            val details = PropertyDetails(hit, region.publicLandAt(lat, lon))
            val digest = details.assessorOwner?.let { name ->
                MessageDigest.getInstance("SHA-256").digest(name.toByteArray())
                    .joinToString("") { "%02x".format(it) }
            }
            assertEquals(row.getString("case"), row.optString("owner_sha256").takeUnless {
                row.isNull("owner_sha256")
            }, digest)
            if (row.getBoolean("additional_line")) assertTrue(details.technical.contains("Publisher owner record line"))
        }
    }
}

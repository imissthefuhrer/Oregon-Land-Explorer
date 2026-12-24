package org.oregonlandexplorer

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class OwnershipRecoveryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val input = File(context.filesDir, "acceptance")
    private val store = PackageStore(context)

    private fun installedMaps() = store.installed().filter { it.kind != "owners" }.associate {
        it.id to (it.enabled to PackageStore.sha(File(it.directory, "manifest.json")))
    }

    @Test fun importCountyBaselines() {
        listOf("Benton-County-Offline.zip", "Tillamook-County-Offline.zip", "Clackamas-and-Oregon-Public-Lands.zip")
            .forEach { name -> File(input, name).inputStream().use { assertTrue(store.importDownload(it) >= 2) } }
        assertEquals(6, store.installed().count { it.kind == "public-land" })
        File(input, "baseline.json").writeText(org.json.JSONObject(installedMaps().mapValues {
            it.value.toString()
        }).toString())
    }

    @Test fun importAndInspectOffline() {
        assertEquals(17L, context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode)
        assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(android.Manifest.permission.INTERNET))
        val baseline = org.json.JSONObject(File(input, "baseline.json").readText())
        val maps = installedMaps()
        assertTrue(baseline.keys().asSequence().all { baseline.getString(it) == maps[it].toString() })
        listOf("benton", "tillamook").forEach { county ->
            File(input, "$county-ownership-enrichment.olepack").inputStream().use {
                assertEquals("$county-ownership-enrichment", store.importPackage(it).id)
            }
        }
        assertEquals(maps, installedMaps())
        val region = Region(context)
        assertEquals(6, region.publicLandPackages.size)
        val cases = JSONArray(File(input, "recovery-cases.json").readText())
        assertEquals(7, cases.length())
        for (index in 0 until cases.length()) {
            val row = cases.getJSONObject(index)
            val lat = row.getDouble("lat")
            val lon = row.getDouble("lon")
            val case = row.getString("case")
            val hit = region.select(lat, lon).single { it.field("parcel_key") == row.getString("key") }
            val details = PropertyDetails(hit, region.publicLandAt(lat, lon))
            assertEquals(case, row.optString("owner").takeUnless { row.isNull("owner") }, digest(details.assessorOwner))
            assertEquals(case, row.optString("parties").takeUnless { row.isNull("parties") },
                digest(details.reportedParties.joinToString("\n")))
            assertEquals(case, row.optString("contacts").takeUnless { row.isNull("contacts") },
                digest(details.mailingContacts.joinToString("\n")))
            if (case == "multiple-parties") assertTrue(details.reportedParties.size > 1)
            if (case == "replaced-owner") assertNotNull(details.historicalOwner)
        }
    }

    private fun digest(value: String?): String? = value?.takeIf { it.isNotEmpty() }?.let {
        MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { byte -> "%02x".format(byte) }
    }
}

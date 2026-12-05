package org.oregonlandexplorer

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point
import java.io.File

class OwnershipSelectionRegressionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val parksSource = "https://maps.prd.state.or.us/arcgis/rest/services/Land_ownership/Oregon_State_Parks/FeatureServer/0"

    private fun land(id: String, source: String, relation: String, agency: String, site: String? = null,
                     classification: String? = null, access: String? = null, fee: String? = null): PublicLandHit {
        val directory = File(context.cacheDir, id).apply { mkdirs() }
        File(directory, "manifest.json").writeText(JSONObject().put("id", id).put("name", id)
            .put("parcel_source", source).put("land_relation", relation)
            .put("extracted_at", "2026-01-01T00:00:00Z").toString())
        return PublicLandHit(MapPackage(directory, true), id, JSONObject().put("agency", agency)
            .put("site", site).put("classification", classification).put("legal_access", access).put("fee_title_holder", fee))
    }

    @Test fun recognizedParksDefaultToRecreationAndClosuresTakePrecedence() {
        for ((site, designation) in listOf("Champoeg State Heritage Area" to "State Heritage Area",
            "Willamette Mission State Park" to "State Park", "Fort Stevens State Park" to "State Park",
            "Example State Recreation Area" to "State Recreation Area")) {
            val park = land("oregon-parks", parksSource, "owned-or-managed", "OPRD", site, designation)
            val details = PropertyDetails(null, listOf(park))
            assertEquals(site, details.recreation.single().name)
            assertTrue(details.access.contains("Generally open"))
        }
        val closed = land("oregon-parks", parksSource, "owned-or-managed", "OPRD",
            "Champoeg State Heritage Area", "State Heritage Area", access = "closed")
        assertTrue(PropertyDetails(null, listOf(closed)).access.startsWith("Closed"))
        val facility = land("oregon-parks", parksSource, "owned-or-managed", "OPRD",
            "Agency Maintenance Facility", "Administration")
        assertTrue(PropertyDetails(null, listOf(facility)).recreation.isEmpty())

        val trailhead = LatLng(45.506704, -123.943551)
        val nearby = LatLng(45.526, -123.955)
        assertTrue(PropertyDetails(null, emptyList(), destination = RecreationEvidence.destination(trailhead)).access.contains("No camping"))
        val parcel = Feature.fromGeometry(null).apply { addStringProperty("legal_access", "private") }
        val details = PropertyDetails(parcel, emptyList(), nearbyRecreation = RecreationEvidence.nearby(nearby),
            destination = RecreationEvidence.destination(nearby))
        assertNotNull(details.nearbyRecreation)
        assertTrue(details.access.startsWith("Permission required"))
    }

    @Test fun designatedForestAndBlmLandsUseAgencyEvidence() {
        val state = land("oregon-odf-management",
            "https://services1.arcgis.com/CD5mKowwN6nIaqd8/arcgis/rest/services/library_bnd_or_land_management_2026/FeatureServer/0",
            "management", "ODF", fee = "Oregon Board of Forestry")
        val national = land("oregon-usfs",
            "https://apps.fs.usda.gov/arcx/rest/services/EDW/EDW_ALPStatusAndEncumbrance_01/MapServer/80",
            "surface-ownership", "USFS", "Siuslaw National Forest", "Acquired")
        val blm = land("oregon-blm",
            "https://services1.arcgis.com/KbxwQRRfWyEYLgp4/arcgis/rest/services/BLM_OR_Management_Ownership_Polygon_Hub/FeatureServer/0",
            "management", "BLM")
        for (record in listOf(state, national, blm)) {
            assertTrue(record.key, PropertyDetails(null, listOf(record)).access.startsWith("Generally open"))
        }
    }

    @Test fun comparesCanonicalAgencyIdentitiesAndPreservesRealConflicts() {
        val state = land("oregon-state-land-inventory", "https://maps.dsl.state.or.us/arcgis/rest/services/SlisPublic/FeatureServer/0",
            "surface-ownership", "Oregon Parks and Recreation Department")
        val alias = land("alias", "fixture", "surface-ownership", "OPRD")
        val assessor = Feature.fromGeometry(null).apply { addStringProperty("OWNERNAME", "STATE OF OREGON-PARKS & REC") }
        val records = PropertyDetails(assessor, listOf(state, alias))
        assertEquals(Ownership.PUBLIC, records.parcelOwnership)
        assertEquals(1, records.pointOwners.size)
        assertFalse(records.discrepancy)
        val different = land("different", "fixture", "surface-ownership", "Oregon Department of Forestry")
        assertFalse(PropertyDetails(assessor, listOf(state, different)).discrepancy)
        assertTrue(PropertyDetails(assessor, listOf(state, different)).ownershipSummary!!.contains("verification"))
        assessor.addStringProperty("OWNERNAME", "Different Owner LLC")
        assertTrue(PropertyDetails(assessor, listOf(state)).discrepancy)
    }

    @Test fun auditedAgencyAliasesKeepOriginalNamesAndAgreeAcrossCountyFormats() {
        val cases = listOf(
            Triple("41041", "STATE OF OREGON PARKS & REC DEPT", "Oregon Parks and Recreation Department"),
            Triple("41007", "Oregon State Dept of Parks & Recreation", "O.P.R.D."),
            Triple("41057", "OREGON, STATE OF PARKS & RECRE", "Parks & Recreation Dept."),
            Triple("41047", "STATE OF OREGON-PARKS & REC BEAVER ISLAND", "Oregon State Parks"),
            Triple("41007", "Oregon State Board Of Forestry", "O.D.F."),
            Triple("41041", "STATE OF OREGON/DEPT OF FORESTRY", "Oregon Department of Forestry"),
            Triple("41041", "UNITED STATES OF AMERICA/BUREAU OF LAND MANAGEMENT YAQUINA HEAD FIELD OFFICE", "BLM"),
            Triple("41047", "U.S.D.I. Bureau of Land Management O&C Lands", "Bureau of Land Management"),
            Triple("41047", "UNITED STATES OF AMERICA WILLAMETTE NATIONAL FOREST", "U.S.F.S."),
            Triple("41047", "U.S. DEPT OF AGRICULTURE FOREST SERVICE", "USDA Forest Service"),
            Triple("41047", "STATE OF OREGON-ODFW ATTN REALTY", "Dept. of Fish & Wildlife"),
            Triple("41047", "STATE OF OREGON-DSL", "Dept. of State Lands"),
            Triple("41047", "STATE OF OREGON-ODOT", "Dept. of Transportation"),
            Triple("41041", "UNITED STATES OF AMERICA FISH & WILDLIFE SERVICE", "FWS"),
            Triple("41041", "UNITED STATES OF AMERICA BONNEVILLE POWER ADM", "BPA"),
            Triple("41041", "UNITED STATES OF AMERICA ARMY CORPS OF ENGINEERS", "USACE"),
            Triple("41007", "Federal Aviation Admin", "FAA"),
            Triple("41005", "Clackamas County", "County of Clackamas"),
            Triple("41007", "Astoria City Of", "City of Astoria")
        )
        for ((county, assessorName, agencyName) in cases) {
            val assessor = Feature.fromGeometry(null).apply {
                addStringProperty("OWNERNAME", assessorName)
                addStringProperty("parcel_key", "$county:fixture:1")
            }
            val agency = land("alias", "fixture", "surface-ownership", agencyName)
            val details = PropertyDetails(assessor, listOf(agency))
            assertFalse("$assessorName and $agencyName should agree", details.discrepancy)
            assertEquals(Ownership.PUBLIC, details.parcelOwnership)
            assertEquals(Ownership.PUBLIC, details.pointOwnership)
            assertEquals(assessorName, details.assessorOwner)
            assertEquals(agencyName, details.pointOwners.single().name)
        }
    }

    @Test fun resolvesJurisdictionAgencyAndNamedPropertyWithoutEquatingAgencies() {
        val cases = listOf(
            Triple("UNITED STATES", "Siuslaw National Forest", "compatible"),
            Triple("U.S. DEPT OF AGRICULTURE", "USFS", "compatible"),
            Triple("STATE OF OREGON", "OPRD", "compatible"),
            Triple("Bureau of Reclamation", "BLM", "verification"),
            Triple("OPRD", "Oregon Department of Forestry", "verification"),
            Triple("Oregon Dept of Energy", "US Department of Energy", "different"),
            Triple("City of Prairie City", "County of Grant", "different"),
            Triple("Oregon Parks & Recreation Department LLC", "OPRD", "different"),
            Triple("ODFODSL", "ODF", "insufficient"),
            Triple("OPRD & Example Owner", "OPRD", "insufficient"),
            Triple("City of Astoria Urban Renewal Agency", "City of Astoria", "insufficient")
        )
        for ((assessorName, agencyName, expected) in cases) {
            val assessor = Feature.fromGeometry(null).apply { addStringProperty("OWNERNAME", assessorName) }
            val agency = land("different", "fixture", "surface-ownership", agencyName)
            val details = PropertyDetails(assessor, listOf(agency))
            assertTrue("$assessorName / $agencyName: ${details.ownershipSummary}",
                details.ownershipSummary!!.contains(expected))
            assertEquals(expected == "different", details.discrepancy)
        }
    }

    @Test fun feeTitleAndManagementRemainSeparateAndHistoryDoesNotConflict() {
        val assessor = Feature.fromGeometry(null).apply {
            addStringProperty("OWNERNAME", "OREGON STATE OF")
            addStringProperty("REPORTED_OWNERNAME", "Historical Owner LLC")
        }
        val managed = land("oregon-parks", parksSource, "owned-or-managed", "OPRD",
            "Champoeg State Heritage Area", "State Heritage Area")
        val details = PropertyDetails(assessor, listOf(managed))
        assertTrue(details.pointOwners.isEmpty())
        assertEquals("Historical Owner LLC", details.historicalOwner)
        assertTrue(details.ownershipSummary!!.contains("compatible"))
        assertFalse(details.discrepancy)
        val federal = land("federal", "fixture", "surface-ownership", "BLM")
        assertTrue(PropertyDetails(assessor, listOf(federal)).discrepancy)
        assertFalse(PropertyDetails(assessor, listOf(federal), parcelInterior = false).discrepancy)
    }

    @Test fun rendersOneTapMarkerAndKeepsPolygonInItsOwnSource() {
        val installed = Region(context)
        val target = installed.manifest.getJSONObject("selection_test")
        val tap = LatLng(target.getDouble("latitude"), target.getDouble("longitude"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun await(check: (MainActivity) -> Boolean) {
                val deadline = SystemClock.elapsedRealtime() + 30000
                while (SystemClock.elapsedRealtime() < deadline) {
                    var passed = false
                    scenario.onActivity { passed = check(it) }
                    if (passed) return
                    Thread.sleep(120)
                }
                fail("Map did not reach expected selection state")
            }
            await { it.ready }
            scenario.onActivity {
                it.map!!.moveCamera(CameraUpdateFactory.newLatLngZoom(tap, 15.0))
                assertTrue(it.selectParcel(tap))
            }
            await {
                val map = it.map ?: return@await false
                val style = map.style ?: return@await false
                val marker = style.getSourceAs<GeoJsonSource>("selection-tap")!!.querySourceFeatures(null)
                val boundary = style.getSourceAs<GeoJsonSource>("selection")!!.querySourceFeatures(null)
                if (marker.isEmpty() || boundary.isEmpty()) return@await false
                // MapLibre source queries can return the same point from adjacent tile buffers.
                for (feature in marker) {
                    val point = feature.geometry() as Point
                    assertEquals(tap.latitude, point.latitude(), 2e-5)
                    assertEquals(tap.longitude, point.longitude(), 2e-5)
                }
                assertTrue(boundary.all { feature -> feature.geometry()?.type() in listOf("Polygon", "MultiPolygon") })
                map.queryRenderedFeatures(map.projection.toScreenLocation(tap), "selected-point").isNotEmpty()
            }
        }
    }
}

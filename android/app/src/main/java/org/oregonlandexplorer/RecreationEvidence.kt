package org.oregonlandexplorer

import org.maplibre.android.geometry.LatLng
import java.util.Locale

internal data class RecreationNotice(val name: String, val access: String, val source: String)

internal object RecreationEvidence {
    private const val BAYOCEAN = "https://www.tillamookcounty.gov/sites/default/files/fileattachments/parks_department/page/8546/day_use_access_fees_qa.pdf"
    private const val BAYOCEAN_RULES = "https://www.tillamookcounty.gov/sites/default/files/fileattachments/ordinance/22693/ordinance42-bayoceanpeninsula.pdf"
    private const val PARKS = "https://stateparks.oregon.gov/index.cfm?do=visit.find"
    private const val CHAMPOEG = "https://stateparks.oregon.gov/index.cfm?do=park.profile&parkId=79"
    private const val WILLAMETTE_MISSION = "https://stateparks.oregon.gov/index.cfm?do=park.profile&parkId=99"
    private const val FORT_STEVENS = "https://stateparks.oregon.gov/index.cfm?do=park.profile&parkId=129"
    private const val FORESTS = "https://www.oregon.gov/odf/Recreation/Pages/default.aspx"
    private const val FOREST_CLOSURES = "https://www.oregon.gov/odf/recreation/pages/roadclosure.aspx"
    private const val PARK_BOUNDARIES = "https://maps.prd.state.or.us/arcgis/rest/services/Land_ownership/Oregon_State_Parks/FeatureServer/0"
    private const val USFS_OWNERSHIP = "https://apps.fs.usda.gov/arcx/rest/services/EDW/EDW_ALPStatusAndEncumbrance_01/MapServer/80"
    private const val BLM_MANAGEMENT = "https://services1.arcgis.com/KbxwQRRfWyEYLgp4/arcgis/rest/services/BLM_OR_Management_Ownership_Polygon_Hub/FeatureServer/0"
    private const val BLM_FEE = "https://edits.nationalmap.gov/arcgis/rest/services/PAD-US/PAD_US_4_1/MapServer/0"
    private val recreationDesignations = setOf(
        "state park", "state recreation area", "state recreation site", "state heritage area",
        "state natural area", "state scenic viewpoint", "state scenic corridor", "state trail",
        "state wayside"
    )
    private val bayoceanParking = LatLng(45.506704, -123.943551)

    // The county publishes an access location. Its distance provides nearby
    // context only and is never used to assign ownership, access or a boundary.
    fun nearby(point: LatLng): RecreationNotice? {
        val metres = bayoceanParking.distanceTo(point)
        if (metres > 5000) return null
        val distance = if (metres < 100) "at the county access point"
            else String.format(Locale.getDefault(), "%.1f km to county parking", metres / 1000)
        return RecreationNotice(
            "Bayocean Peninsula · Public day-use recreation · $distance",
            "Hiking and beach access from the county trailhead. No camping. Vehicle access beyond the parking area is restricted. The peninsula has mixed ownership.",
            "$BAYOCEAN\n$BAYOCEAN_RULES"
        )
    }

    // Use the published trailhead point for day-use access, with a small tap tolerance.
    fun destination(point: LatLng): RecreationNotice? = if (bayoceanParking.distanceTo(point) <= 20) {
        RecreationNotice("Bayocean Peninsula day-use access",
            "Open for public day use via the county trailhead. No camping. Vehicle access beyond the parking area is restricted.",
            "$BAYOCEAN\n$BAYOCEAN_RULES")
    } else null

    fun park(site: String?, designation: String?, source: String, agency: String?): RecreationNotice? {
        if (source != PARK_BOUNDARIES || site == null || agency != OPRD) return null
        val name = site.lowercase(Locale.ROOT)
        val open = "Generally open for recreation in designated visitor areas."
        return when (name) {
            "champoeg state heritage area", "champoeg state park", "champoeg state heritage site" ->
                RecreationNotice(site, "$open Park hours, posted closures and parking rules apply.", CHAMPOEG)
            "willamette mission state park" -> RecreationNotice(site,
                "$open Reservable facilities close Oct. 1 through May 14. Flooding may close trails and facilities.", WILLAMETTE_MISSION)
            "fort stevens state park" -> RecreationNotice(site,
                "$open Day-use parking permits and seasonal beach restrictions apply.", FORT_STEVENS)
            else -> {
                val label = designation?.lowercase(Locale.ROOT)
                if (label !in recreationDesignations &&
                    !(label in setOf(null, "unknown") && recreationDesignations.any { name.endsWith(" $it") })) return null
                RecreationNotice(site, "$open Park hours, rules and posted closures apply.", PARKS)
            }
        }
    }

    fun federal(id: String, source: String, site: String?, classification: String?, agency: String?): RecreationNotice? =
        when {
            id == "oregon-usfs" && source == USFS_OWNERSHIP && agency == "usda forest service" &&
                site != null && site.contains("National Forest", ignoreCase = true) &&
                classification in setOf("Acquired", "Reserved Public Domain") -> RecreationNotice(site,
                "Generally open for recreation on National Forest System lands. Forest orders, permits and seasonal closures apply.",
                "https://www.fs.usda.gov/r06/alerts")
            agency == "bureau of land management" &&
                ((id == "oregon-blm" && source == BLM_MANAGEMENT) ||
                    (id == "oregon-blm-fee" && source == BLM_FEE && classification == "Fee")) ->
                RecreationNotice(site ?: "BLM public lands",
                    "Generally open for recreation on BLM public lands. Site rules, route restrictions and closure orders apply.",
                    "https://www.blm.gov/programs/fire/regional-info/oregon-washington/fire-restrictions")
            else -> null
        }

    fun restriction(access: String?): String? = when (access?.lowercase(Locale.ROOT)) {
        "closed", "no", "no public access" -> "Closed to public access according to the installed record."
        "restricted", "permit required", "permit" -> "Public access is restricted. Check permitted activities and access requirements."
        "private", "permission required" -> "Permission required unless a public route or easement applies."
        else -> null
    }

    val stateForest = RecreationNotice(
        "Oregon state forest recreation",
        "Generally open for recreation in designated areas. Seasonal road restrictions and closures for weather or forest operations may apply.",
        "$FORESTS\n$FOREST_CLOSURES"
    )
}

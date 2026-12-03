package org.oregonlandexplorer

import org.maplibre.android.geometry.LatLng
import java.util.Locale

internal data class RecreationNotice(val name: String, val access: String, val source: String)

internal object RecreationEvidence {
    private const val BAYOCEAN = "https://www.tillamookcounty.gov/sites/default/files/fileattachments/parks_department/page/8546/day_use_access_fees_qa.pdf"
    private const val BAYOCEAN_RULES = "https://www.tillamookcounty.gov/sites/default/files/fileattachments/ordinance/22693/ordinance42-bayoceanpeninsula.pdf"
    private const val PARKS = "https://stateparks.oregon.gov/index.cfm?do=visit.find"
    private const val FORT_STEVENS = "https://stateparks.oregon.gov/index.cfm?do=park.profile&parkId=129"
    private const val FORESTS = "https://www.oregon.gov/odf/Recreation/Pages/default.aspx"
    private const val FOREST_CLOSURES = "https://www.oregon.gov/odf/recreation/pages/roadclosure.aspx"
    private const val PARK_BOUNDARIES = "https://maps.prd.state.or.us/arcgis/rest/services/Land_ownership/Oregon_State_Parks/FeatureServer/0"
    private val recreationDesignations = setOf("State Park", "State Recreation Area", "State Recreation Site")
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

    fun park(site: String?, designation: String?, source: String): RecreationNotice? {
        if (source != PARK_BOUNDARIES || site == null || designation !in recreationDesignations) return null
        return if (site == "Fort Stevens State Park") RecreationNotice(
            site, "Generally open for recreation in designated areas. Facility hours, campground availability and beach vehicle rules vary.", FORT_STEVENS
        ) else RecreationNotice(
            site, "Public recreation in designated visitor areas. Site hours and restrictions vary.", PARKS
        )
    }

    val stateForest = RecreationNotice(
        "Oregon state forest recreation",
        "Generally open for recreation in designated areas. Seasonal road restrictions and closures for weather or forest operations may apply.",
        "$FORESTS\n$FOREST_CLOSURES"
    )
}

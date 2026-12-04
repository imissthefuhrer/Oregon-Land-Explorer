package org.oregonlandexplorer

import java.util.Locale
import org.json.JSONObject
import org.maplibre.geojson.Feature

internal const val SELECTION_COLOR = "#FFEB00"
internal const val PUBLIC_COLOR = "#16644B"
internal const val PRIVATE_COLOR = "#763C56"
internal const val UNKNOWN_COLOR = "#535B64"

internal fun publicLandColor(relation: String) = when (relation) {
    "surface-ownership" -> "#28765E"
    "management" -> "#B17C29"
    "owned-or-managed" -> "#277B9A"
    else -> "#8064A2"
}

internal fun Feature.field(key: String): String? =
    getProperty(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.takeIf { it.isNotEmpty() }

internal enum class Ownership { PUBLIC, PRIVATE, UNKNOWN }

internal data class ReportedOwner(val name: String, val kind: Ownership)

private fun normalized(name: String) = name.lowercase(Locale.ROOT)
    .replace("&", " and ").replace(Regex("[^a-z0-9 ]"), " ").replace(Regex(" +"), " ").trim()

internal const val OPRD = "oregon parks and recreation department"
private const val ODF = "oregon department of forestry"
private const val BLM = "bureau of land management"
private const val USFS = "usda forest service"

private val agencyWords = Regex("""\b(dept|rec|recre|admin|adm)\b""")
private val oregonPrefix = Regex("""^(?:state of (?:oregon|or)|oregon state of|oregon state|oregon|or) """)
private val federalPrefix = Regex("""^(?:united states(?: of america)?|u s(?: a| d i)?|usa|usdi|us) """)

private val oregonAgencyAliases = buildMap {
    fun agency(canonical: String, vararg aliases: String) {
        aliases.forEach { put(it, canonical) }
    }
    agency(OPRD, "oprd", "o p r d", "parks and recreation department", "parks and recreation",
        "department of parks and recreation", "state parks", "parks and recreation departmentv",
        "parks and recreation department attn real estate services", "parks and recreation beaver island",
        "parks and recreation eldridge bar", "parks and recreation mcclain is")
    agency(ODF, "odf", "o d f", "department of forestry", "forestry department", "board of forestry",
        "board of fore", "forestry", "forestry oregon state forestry department")
    agency("oregon department of fish and wildlife", "odfw", "o d f w", "department of fish and wildlife",
        "department fish and wildlife", "department of fish", "oreogn department of fish and wildlife",
        "odfw attn realty", "odfw c o realty")
    agency("oregon department of state lands", "odsl", "o d s l", "dsl", "d s l",
        "department of state lands", "division of state lands", "div of state lands")
    agency("oregon department of transportation", "odot", "o d o t", "department of transportation",
        "oregon state department of transportation", "state highway", "hwy",
        "odot region 2 hdqtrs", "odot attn right of way section")
    agency("oregon department of administrative services", "das", "department of administrative services",
        "department of administration services")
    agency("oregon department of aviation", "department of aviation", "aviation", "board of aeronautics")
    agency("oregon department of corrections", "department of corrections", "corrections")
    agency("oregon department of energy", "odoe")
    agency("oregon military department", "military department", "department of military")
    agency("oregon water resources department", "water resources department", "water resources")
}

private val federalAgencyAliases = buildMap {
    fun agency(canonical: String, vararg aliases: String) {
        aliases.forEach { put(it, canonical) }
    }
    agency(BLM, "blm", "b l m", "bureau of land management", "bureau of land management oc lands",
        "bureau of land management o c lands", "bureau of land management o and c lands",
        "bureau of land management yaquina head field office", "department of interior blm",
        "department of interior and bureau of land management")
    agency(USFS, "usfs", "u s f s", "forest service", "usda forest service", "u s d a forest service",
        "department of agriculture forest service", "willamette national forest", "mt hood national forest")
    agency("us fish and wildlife service", "fws", "f w s", "usfws", "u s f w s", "fish and wildlife service")
    agency("us bureau of reclamation", "usbr", "u s b r", "bureau of reclamation")
    agency("us army corps of engineers", "usace", "u s a c e", "army corps of engineers")
    agency("us national park service", "nps", "n p s", "national park service")
    agency("us general services administration", "gsa", "g s a", "general services administration")
    agency("us coast guard", "coast guard", "us coast guard", "cg", "c g", "us coast guard district 13")
    agency("bonneville power administration", "bpa", "b p a", "bonneville power administration")
    agency("federal aviation administration", "faa", "f a a", "federal aviation administration")
    agency("us department of defense", "dod", "d o d", "department of defense")
}

private val municipalOwnerAliases = listOf("astoria", "cannon beach", "gearhart", "nehalem", "seaside",
    "warrenton", "wheeler").associate { "$it city of" to "city of $it" } + ("butte falls town of" to "town of butte falls")

internal fun ownerIdentity(name: String): String {
    val original = normalized(name)
    // Apply abbreviations and jurisdiction prefixes only during exact agency
    // lookup. Keep unrecognized names, trusts and joint owners distinct.
    val candidate = agencyWords.replace(original) {
        when (it.value) {
            "dept" -> "department"
            "rec", "recre" -> "recreation"
            else -> "administration"
        }
    }
    val stateAgency = oregonPrefix.replaceFirst(candidate, "")
    val federalAgency = federalPrefix.replaceFirst(candidate, "")
    val county = original.removePrefix("county of ").removeSuffix(" county of")
    return oregonAgencyAliases[stateAgency] ?: federalAgencyAliases[candidate] ?: federalAgencyAliases[federalAgency]
        ?: municipalOwnerAliases[original]
        ?: when {
            county != original && county in counties -> "$county county"
            original == "oregon state parks" -> OPRD
            original == "oregon state of" -> "state of oregon"
            stateAgency != candidate && stateAgency == "department of energy" -> "oregon department of energy"
            original in setOf("usa", "u s a", "united states of america") -> "united states"
            original == "usda" || original == "u s d a" || federalAgency != candidate &&
                federalAgency == "department of agriculture" -> "us department of agriculture"
            federalAgency != candidate && federalAgency == "department of energy" -> "us department of energy"
            else -> original
        }
}

private val privateEntity = Regex(""" (llc|llp|inc|incorporated|corp|corporation|ltd)$""")
private val governmentName = Regex(
    """^(city of |town of |county of |(?:us|usdi) (?:bureau|department|army|coast guard|fish and wildlife service|general services administration|national park service)\b|oregon (?:state )?(?:department|board)\b)|\b(?:school|sanitary|conservation) dist(?:rict)?\b"""
)
private val publicOwners = setOf(
    "metro", "state of oregon", "united states", "usda forest service", "bureau of land management",
    "oregon parks and recreation department", "oregon state land board", "state land board",
    "oregon department of forestry",
    "oregon state university", "university of oregon", "portland state university",
    "bonneville power administration", "federal aviation administration", "port of portland",
    "us department of agriculture", "us department of energy"
) + oregonAgencyAliases.values + federalAgencyAliases.values
private val counties = (1..71 step 2).mapNotNull { OregonCounty.name("41" + it.toString().padStart(3, '0')) }
    .map { normalized(it) }.toSet()

private fun namedOwnership(name: String): Ownership {
    val identity = ownerIdentity(name)
    return when {
        identity in publicOwners || governmentName.containsMatchIn(identity) ||
            (identity.endsWith(" county") && identity.removeSuffix(" county") in counties) -> Ownership.PUBLIC
        identity == "private" || identity == "portland general electric" || privateEntity.containsMatchIn(identity) -> Ownership.PRIVATE
        else -> Ownership.UNKNOWN
    }
}

internal class PublicLandHit(val pack: MapPackage, val key: String, private val fields: JSONObject) {
    private fun field(name: String) =
        if (fields.isNull(name)) null else fields.optString(name).trim().takeIf { it.isNotEmpty() }

    private val manifest get() = pack.manifest
    private val source get() = manifest.getString("parcel_source")
    private val dataset get() = manifest.getString("name")
    private val relation = manifest.getString("land_relation")
    val role = when (relation) {
        "surface-ownership" -> "Surface ownership"
        "management" -> "Land management"
        "owned-or-managed" -> "Owned or managed"
        else -> "Administrative boundary"
    }
    val agency = field("agency")
    val site = field("site")
    private val classification = field("classification")
    private val feeHolder = field("fee_title_holder")
    private val odfFee = pack.id == "oregon-odf-management" && relation == "management" &&
        source == "https://services1.arcgis.com/CD5mKowwN6nIaqd8/arcgis/rest/services/library_bnd_or_land_management_2026/FeatureServer/0"
    val hasExplicitFeeTitle = odfFee && feeHolder != null
    val owner: ReportedOwner? = when {
        odfFee -> feeHolder?.let { ReportedOwner(it, namedOwnership(it)) }
        relation == "surface-ownership" -> agency?.takeUnless { normalized(it) in setOf("not stateowned", "not state owned") }?.let {
            val kind = if (pack.id == "oregon-state-land-inventory" &&
                source == "https://maps.dsl.state.or.us/arcgis/rest/services/SlisPublic/FeatureServer/0"
            ) Ownership.PUBLIC else namedOwnership(it)
            ReportedOwner(it, kind)
        }
        else -> null
    }

    val management: String? = when {
        odfFee && agency == "LG" && classification == "Local Government" -> "Local government"
        relation == "management" ->
            listOfNotNull(agency, classification?.takeIf { odfFee }).distinct().joinToString(" · ").ifEmpty { null }
        else -> null
    }

    private val agencyIdentity = agency?.let(::ownerIdentity)
    val recreation = RecreationEvidence.park(site, classification, source, agencyIdentity)
        ?: RecreationEvidence.stateForest.takeIf {
            odfFee && agencyIdentity == ODF && feeHolder?.let(::ownerIdentity) == ODF
        }
        ?: RecreationEvidence.federal(pack.id, source, site, classification, agencyIdentity)
    val accessRestriction = RecreationEvidence.restriction(field("legal_access") ?: field("access"))

    val label = listOfNotNull(site ?: owner?.name ?: agency, role).joinToString(" · ")
    val technical: String get() = listOfNotNull(
        dataset, role, agency, site, classification, feeHolder?.let { "Fee title holder: $it" },
        field("source_record_id")?.let { "Source record: $it" },
        "Retrieved: ${manifest.getString("extracted_at")}",
        manifest.optString("source_updated_at").takeUnless { it.isBlank() || it == "null" }?.let { "Published update: $it" },
        source
    ).joinToString("\n")
}

internal class PropertyDetails(
    parcel: Feature?, val land: List<PublicLandHit>, selectedLand: PublicLandHit? = null,
    val nearbyRecreation: RecreationNotice? = null, destination: RecreationNotice? = null
) {
    private fun usableName(name: String?) = name?.takeUnless {
        normalized(it) in setOf("", "not available", "unknown", "withheld", "null", "na", "none")
    }
    val assessorOwner = usableName(parcel?.field("OWNERNAME"))
    val historicalOwner = usableName(parcel?.field("REPORTED_OWNERNAME"))
    val parcelOwnership = when (parcel?.field("ownership_class")?.lowercase(Locale.ROOT)) {
        "public" -> Ownership.PUBLIC
        "private" -> Ownership.PRIVATE
        else -> assessorOwner?.let(::namedOwnership) ?: Ownership.UNKNOWN
    }
    private val pointRecords = if (selectedLand == null) land else listOf(selectedLand) + land.filter { it !== selectedLand }
    val pointOwners = pointRecords.mapNotNull { it.owner }.distinctBy { ownerIdentity(it.name) }
    private val pointOwnershipKinds = pointOwners.map { it.kind }.filter { it != Ownership.UNKNOWN }.distinct()
    val pointOwnership = pointOwnershipKinds.singleOrNull() ?: Ownership.UNKNOWN
    private val namedPointOwners = pointOwners.filter { ownerIdentity(it.name) != "private" }
    val discrepancy = namedPointOwners.size > 1 || pointOwnershipKinds.size > 1 || pointOwners.any {
        (assessorOwner != null && ownerIdentity(it.name) != "private" && ownerIdentity(assessorOwner) != ownerIdentity(it.name)) ||
            (parcelOwnership != Ownership.UNKNOWN && it.kind != Ownership.UNKNOWN && parcelOwnership != it.kind)
    }

    val recreation = (listOfNotNull(destination) + pointRecords.mapNotNull { it.recreation }).distinct()
    private val restrictions = (listOfNotNull(RecreationEvidence.restriction(parcel?.field("legal_access"))) +
        pointRecords.mapNotNull { it.accessRestriction }).distinct()
    val management = pointRecords.mapNotNull { it.management }.distinct()
    val access = when {
        restrictions.isNotEmpty() -> restrictions.joinToString("\n")
        recreation.isNotEmpty() -> recreation.map { it.access }.distinct().joinToString("\n")
        !discrepancy && (parcelOwnership == Ownership.PRIVATE || pointOwnership == Ownership.PRIVATE) ->
            "Permission required unless a public route or easement applies."
        else -> "Access information unavailable"
    }
    val headline = when {
        discrepancy -> "Ownership records differ"
        parcelOwnership == Ownership.PUBLIC -> "Public ownership reported"
        parcelOwnership == Ownership.PRIVATE -> "Private property reported"
        pointOwnership == Ownership.PUBLIC -> "Publicly owned land reported"
        pointOwnership == Ownership.PRIVATE -> "Privately owned land reported"
        assessorOwner != null || namedPointOwners.isNotEmpty() -> "Owner reported"
        historicalOwner != null -> "Last reported owner"
        recreation.isNotEmpty() -> "Public recreation area"
        management.isNotEmpty() -> "Government-managed land reported"
        nearbyRecreation != null && parcel == null && land.isEmpty() -> "Nearby public recreation"
        else -> "Ownership unknown"
    }
    val color = when {
        discrepancy -> "#825100"
        Ownership.PUBLIC in listOf(parcelOwnership, pointOwnership) -> PUBLIC_COLOR
        Ownership.PRIVATE in listOf(parcelOwnership, pointOwnership) -> PRIVATE_COLOR
        else -> UNKNOWN_COLOR
    }
    val county = parcel?.field("parcel_key")?.substringBefore(':')?.let(OregonCounty::name)
    private val sourceAcres = parcel?.assessorAcres()
    val acres = sourceAcres ?: parcel?.field("calculated_acres")?.toDoubleOrNull()
    val acreageCalculated = acres != null && sourceAcres == null
    val sites = pointRecords.mapNotNull { it.site }.distinct()
    val ownedOrManaged = pointRecords.filter { it.role == "Owned or managed" }.mapNotNull { it.agency }.distinct()
    val administrative = pointRecords.filter { it.role == "Administrative boundary" }.map { it.label }.distinct()
    val hasParcel = parcel != null
    val technical = (listOf(
        "Tax lot" to "TAXLOT", "Account" to "TAXACCT", "Parcel number" to "parcel_number",
        "Owner record" to "owner_data_status", "Historical or unverified owner" to "REPORTED_OWNERNAME",
        "Historical ownership source" to "historical_owner_source",
        "Ownership source" to "owner_source", "Owner data date" to "owner_data_as_of",
        "Owner record retrieved" to "owner_retrieved_utc", "Source extract" to "source_extracted_at",
        "Region" to "source_package", "Parcel publisher" to "parcel_source",
        "Geometry note" to "geometry_repair_note"
    ).mapNotNull { (label, key) -> parcel?.field(key)?.let { "$label: $it" } } +
        pointRecords.map { it.technical }.distinct() +
        (recreation + listOfNotNull(nearbyRecreation)).map { "${it.name}\n${it.source}" }).joinToString("\n\n")
}

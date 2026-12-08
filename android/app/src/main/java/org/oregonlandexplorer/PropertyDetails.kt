package org.oregonlandexplorer

import java.util.Locale
import org.json.JSONObject
import org.oregonlandexplorer.ownership.Resolver
import org.oregonlandexplorer.ownership.Resolver.*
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

private fun Feature.reportedNames(key: String): List<String> =
    getProperty(key)?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull {
        it.takeIf { value -> value.isJsonPrimitive && value.asJsonPrimitive.isString }
            ?.asString?.let(Resolver::usable)
    }.orEmpty()

internal typealias Ownership = Resolver.Kind

internal data class ReportedOwner(val name: String, val kind: Ownership)

internal const val OPRD = "us-or:oprd"
private const val ODF = "us-or:odf"

internal class PublicLandHit(val pack: MapPackage, val key: String, private val fields: JSONObject,
    val interior: Boolean = true
) {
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
    private val resolver get() = OwnershipRules.resolver
    private val odfFee = Resolver.explicitFee(pack.id, source, relation)
    val hasExplicitFeeTitle = odfFee && feeHolder != null
    val title = resolver.landTitle(pack.id, source, relation, agency, feeHolder)
    val administration = resolver.landRole(relation, agency)
    val owner = title.name?.let { ReportedOwner(it, title.kind) }

    val management: String? = when {
        odfFee && agency == "LG" && classification == "Local Government" -> "Local government"
        relation == "management" ->
            listOfNotNull(agency, classification?.takeIf { odfFee }).distinct().joinToString(" · ").ifEmpty { null }
        else -> null
    }

    private val agencyIdentity = resolver.recognize(agency)?.id
    val recreation = RecreationEvidence.park(site, classification, source, agencyIdentity)
        ?: RecreationEvidence.stateForest.takeIf {
            odfFee && agencyIdentity == ODF && resolver.recognize(feeHolder)?.id == ODF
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
    val nearbyRecreation: RecreationNotice? = null, destination: RecreationNotice? = null,
    parcelInterior: Boolean = true
) {
    private val resolver = OwnershipRules.resolver
    private val legacyBentonParty = parcel?.field("parcel_key")?.startsWith("41003:") == true &&
        parcel?.field("owner_source")?.contains("/TaxlotOwners/") == true
    private val assessor = resolver.claim(parcel?.field("OWNERNAME").takeUnless { legacyBentonParty },
        Role.TITLE, parcel?.field("ownership_class"))
    val assessorOwner: String? = assessor.name
    val assessorOwners = (listOfNotNull(assessorOwner, parcel?.field("OWNER_SECONDARY"), parcel?.field("OWNER_ADDITIONAL")))
        .mapNotNull(Resolver::usable).distinctBy { it.lowercase(Locale.ROOT) }
    val historicalOwner: String? = Resolver.usable(parcel?.field("REPORTED_OWNERNAME"))
    val reportedParties = (parcel?.reportedNames("OWNER_PARTIES").orEmpty() +
        listOfNotNull(parcel?.field("OWNERNAME").takeIf { legacyBentonParty })).distinct()
    val mailingContacts = parcel?.reportedNames("OWNER_CONTACTS").orEmpty()
    val parcelOwnership: Ownership = if (assessor.mineralInterest) Ownership.UNKNOWN else assessor.kind
    private val pointRecords = if (selectedLand == null) land else listOf(selectedLand) + land.filter { it !== selectedLand }
    private val titleRecords = pointRecords.filter { it.title.name != null || it.title.kind != Ownership.UNKNOWN }
    val pointOwners = titleRecords.mapNotNull { hit ->
        hit.owner?.let { (hit.title.entity?.id?.takeIf(String::isNotEmpty) ?: it.name.lowercase(Locale.ROOT)) to it }
    }.distinctBy { it.first }.map { it.second }
    private val pointOwnershipKinds = titleRecords.filterNot { it.title.mineralInterest }.map { it.title.kind }.filter { it != Ownership.UNKNOWN }.distinct()
    val pointOwnership = pointOwnershipKinds.singleOrNull() ?: Ownership.UNKNOWN
    private val comparisons = buildList {
        if (parcel != null) for (hit in titleRecords) {
            add(resolver.compare(assessor, hit.title, parcelInterior && hit.interior))
        }
        for ((index, left) in titleRecords.withIndex()) for (right in titleRecords.drop(index + 1)) {
            add(resolver.compare(left.title, right.title, left.interior && right.interior))
        }
        for (hit in pointRecords.filter { it.administration.role in setOf(Role.MANAGEMENT, Role.OWNED_OR_MANAGED) }) {
            val titles = listOf(assessor) + titleRecords.filter { it !== hit }.map { it.title }
            addAll(titles.map { resolver.compare(it, hit.administration, true) }.filter { it.status == Status.COMPATIBLE })
        }
    }
    val discrepancy = comparisons.any { it.status == Status.CONTRADICTION }
    val ownershipSummary = when {
        discrepancy -> "Current sources report different ownership for the tapped area."
        comparisons.any { it.reason in setOf(Reason.DISTINCT_AGENCIES, Reason.BOUNDARY_SCOPE) } ->
            "Ownership or agency responsibility needs verification for this area."
        comparisons.any { it.reason == Reason.TITLE_AND_MANAGEMENT || it.reason == Reason.PRINCIPAL_AND_AGENCY } ->
            "Ownership and agency records are compatible."
        comparisons.any { it.status == Status.NAMING } -> "Sources use different names for the same owner."
        comparisons.any { it.status == Status.CONSISTENT } -> "Ownership records agree."
        comparisons.any { it.reason == Reason.DIFFERENT_INTEREST } || assessor.mineralInterest ->
            "The available records describe different land interests or mineral rights."
        comparisons.isNotEmpty() -> "Available records are insufficient to compare ownership."
        else -> null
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
        Ownership.TRIBAL in listOf(parcelOwnership, pointOwnership) -> "Tribal ownership reported"
        assessorOwners.size > 1 -> "Multiple owners reported"
        assessorOwners.isNotEmpty() || pointOwners.isNotEmpty() -> "Owner reported"
        reportedParties.size > 1 -> "Multiple ownership parties reported"
        reportedParties.isNotEmpty() -> "Ownership party reported"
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
        "Assessor owner" to "OWNERNAME", "Source ownership classification" to "ownership_class",
        "Tax lot" to "TAXLOT", "Account" to "TAXACCT", "Parcel number" to "parcel_number",
        "Owner record" to "owner_data_status", "Historical or unverified owner" to "REPORTED_OWNERNAME",
        "Historical ownership source" to "historical_owner_source",
        "Ownership source" to "owner_source", "Owner data date" to "owner_data_as_of",
        "Owner record retrieved" to "owner_retrieved_utc", "Source extract" to "source_extracted_at",
        "Region" to "source_package", "Parcel publisher" to "parcel_source",
        "Geometry note" to "geometry_repair_note"
    ).mapNotNull { (label, key) -> parcel?.field(key)?.let { "$label: $it" } } +
        pointRecords.map { it.technical }.distinct() +
        comparisons.map { "Ownership comparison · " + it.reason.name.lowercase(Locale.ROOT).replace('_', ' ') }.distinct() +
        (recreation + listOfNotNull(nearbyRecreation)).map { "${it.name}\n${it.source}" }).joinToString("\n\n")
}

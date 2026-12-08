package org.oregonlandexplorer

import java.io.File
import org.json.JSONObject
import org.maplibre.geojson.Feature

internal object OwnershipEnrichment {
    private val textFields = setOf(
        "OWNERNAME", "REPORTED_OWNERNAME", "ownership_class", "owner_data_status",
        "owner_data_as_of", "owner_source", "historical_owner_source", "owner_match_status"
    )
    private val listFields = setOf("OWNER_PARTIES", "OWNER_CONTACTS")
    private val digest = Regex("[0-9a-f]{64}")

    private fun attributes(raw: String): JSONObject {
        require(raw.length <= 131072)
        val data = JSONObject(raw)
        require(data.length() > 0)
        for (field in data.keys()) {
            when {
                field in listFields -> {
                    val items = data.getJSONArray(field)
                    require(items.length() <= 4096)
                    for (index in 0 until items.length()) {
                        val value = items.get(index)
                        require(value is String && value.length in 1..1024)
                    }
                }
                field == "OWNERNAME" && data.isNull(field) -> Unit
                field in textFields -> {
                    val value = data.get(field)
                    require(value is String && value.length in 1..4096)
                }
                else -> error("Unexpected ownership attribute")
            }
        }
        return data
    }

    fun validate(file: File, manifest: JSONObject, deep: Boolean) {
        val county = manifest.getString("county")
        require(OregonCounty.name(county) != null && manifest.getString("source_label").isNotBlank())
        require(manifest.getString("identity_strategy") == "installed-parcel-key-taxlot-geometry-v1")
        val count = manifest.getInt("owner_count")
        require(count in 1..manifest.getInt("parcel_count") && count <= 250000)
        ParcelDatabase.open(file).use { db ->
            fun scalar(sql: String) = db.rawQuery(sql, null).use { require(it.moveToFirst()); it.getString(0) }
            require(scalar("PRAGMA application_id") == 0x4f4c454f.toString() && scalar("PRAGMA user_version") == "3")
            require(scalar("SELECT count(*) FROM sqlite_master WHERE type IN ('trigger','view')") == "0")
            require(scalar("SELECT count(*) FROM enrichment").toInt() == count)
            require(scalar("SELECT name FROM pragma_table_info('enrichment') WHERE pk=1") == "parcel_key")
            if (deep) {
                require(scalar("PRAGMA integrity_check") == "ok")
                db.rawQuery("SELECT parcel_key,taxlot,geometry_sha256,attributes FROM enrichment", null).use { rows ->
                    while (rows.moveToNext()) {
                        require(rows.getString(0).startsWith("$county:") && rows.getString(0).length <= 256)
                        require(rows.getString(1).length <= 128 && digest.matches(rows.getString(2)))
                        attributes(rows.getString(3))
                    }
                }
            }
        }
    }

    fun apply(feature: Feature, key: String, packages: List<MapPackage>) {
        val binding = feature.field("owner_geometry_binding") ?: return
        val county = key.substringBefore(':')
        val taxlot = feature.field("TAXLOT").orEmpty()
        val candidates = packages.filter { it.manifest.getString("county") == county }
            .sortedWith(compareByDescending<MapPackage> { java.time.Instant.parse(it.manifest.getString("extracted_at")) }
                .thenByDescending { it.manifest.getInt("revision") }.thenBy { it.id })
        for (pack in candidates) {
            val raw = ParcelDatabase.open(File(pack.directory, "owners.sqlite")).use { db ->
                db.rawQuery(
                    "SELECT attributes FROM enrichment WHERE parcel_key=? AND taxlot=? AND geometry_sha256=?",
                    arrayOf(key, taxlot, binding)
                ).use { if (it.moveToFirst()) it.getString(0) else null }
            } ?: continue
            val update = attributes(raw)
            for (field in update.keys()) {
                if (update.isNull(field)) feature.removeProperty(field)
                else if (field in listFields) {
                    feature.addProperty(field, com.google.gson.JsonParser.parseString(update.getJSONArray(field).toString()))
                } else feature.addStringProperty(field, update.getString(field))
            }
            return
        }
    }
}

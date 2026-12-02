package org.oregonlandexplorer

import android.content.Context
import android.os.StatFs
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipFile

/** Complete county ZIP, including APK/instructions. APK bytes are checked, never executed. */
class CountyBundle private constructor(private val stage: File,val manifest: JSONObject,val packages: List<File>): Closeable {
    override fun close() { stage.deleteRecursively() }
    fun validateInstalled(registry: JSONObject,root: File) {
        val descriptions=manifest.getJSONArray("packages")
        if (manifest.getInt("schema_version") >= 2) {
            var parcels = 0
            var owners = 0
            val county = manifest.getString("county")
            for(i in 0 until descriptions.length()) {
                val entry = descriptions.getJSONObject(i)
                val id = entry.getString("id")
                val pack = MapPackage(File(root,registry.getJSONObject(id).getString("current")),true)
                require(pack.id == id && pack.kind == entry.getString("kind"))
                require(pack.payloadBytes == entry.getLong("installed_bytes"))
                if(pack.kind == "parcels") {
                    require(pack.manifest.getString("county") == county)
                    val count = pack.manifest.getInt("parcel_count")
                    val named = pack.manifest.getInt("owner_count")
                    require(named in 0..count) { "Invalid parcel owner count" }
                    owners += named
                    parcels += count
                }
                if (pack.kind == "public-land") require(pack.manifest.getInt("owner_count") == 0)
            }
            require(parcels == manifest.getInt("parcel_count")) { "Bundle parcel count mismatch" }
            require(owners == manifest.getInt("owner_count")) { "Bundle owner count mismatch" }
            return
        }
        var parcels=0;var owners=0
        for(i in 0 until descriptions.length()) {
            val d=descriptions.getJSONObject(i);val m=MapPackage(File(root,registry.getJSONObject(d.getString("id")).getString("current")),true).manifest
            require(m.getString("kind")==d.getString("kind")) { "Bundle package kind mismatch" }
            if(m.getString("kind")=="parcels") {require(m.optString("source_namespace")=="marion-open");parcels+=m.getInt("parcel_count")}
            if(m.getString("kind")=="owners") {require(!m.optBoolean("test_data") && OwnerDatabase.observed(m));owners+=m.getInt("owner_count")}
        }
        require(parcels==115870 && owners==115870) { "Complete county bundle must contain all 115,870 parcels and ownership records" }
    }
    companion object {
        private const val LIMIT=512L*1024*1024
        private const val EXPANSION_INSTALLED_LIMIT = 2 * LIMIT
        fun open(context: Context,file: File,progress: (String)->Unit): CountyBundle {
            val stage=File(context.cacheDir,"county-bundle-${UUID.randomUUID()}").apply { mkdirs() }
            try {
                ZipFile(file).use { zip ->
                    val entries=zip.entries().asSequence().toList()
                    require(entries.size in 4..66 && entries.none { it.isDirectory } && entries.map { it.name }.toSet().size==entries.size) { "Unexpected, duplicate or incomplete county ZIP entries" }
                    val header=zip.getEntry("bundle.json") ?: error("Missing bundle.json")
                    require(header.size in 1..131072)
                    val m=JSONObject(zip.getInputStream(header).bufferedReader().use { it.readText() })
                    val schema = m.getInt("schema_version")
                    val descriptions = m.getJSONArray("packages")
                    val extras = m.optJSONArray("extras") ?: org.json.JSONArray()
                    when(schema) {
                        1 -> {
                            require(m.getString("id")=="marion-county-complete" && m.getString("county")=="41047")
                            require(m.getInt("parcel_count")==115870 && m.getInt("owner_count")==115870)
                            require(descriptions.length()==18 && extras.length()==2) { "Marion County ZIP is incomplete" }
                            val catalog=JSONObject(context.assets.open("county-catalog.json").bufferedReader().use { it.readText() }).getJSONArray("packages")
                            val expectedIds=(0 until catalog.length()).map { catalog.getJSONObject(it).getString("id") }.toSet()+setOf("marion-outdoors","marion-private-owners")
                            require((0 until descriptions.length()).map { descriptions.getJSONObject(it).getString("id") }.toSet()==expectedIds)
                        }
                        2, 3 -> {
                            val fips = m.getString("county")
                            require(OregonCounty.name(fips) != null && m.getString("id")=="county-$fips")
                            val parcelCount = m.getInt("parcel_count")
                            require(parcelCount > 0 && m.getInt("owner_count") in 0..parcelCount)
                            require(extras.length() == 0 && descriptions.length() in 2..32)
                            val kinds = (0 until descriptions.length()).map { descriptions.getJSONObject(it).getString("kind") }
                            val parcels = kinds.count { it == "parcels" }
                            val layers = kinds.count { it == "public-land" }
                            require(kinds.count { it == "vector" } == 1 && parcels > 0 && parcels + layers + 1 == kinds.size)
                            require(if (schema == 2) layers == 0 else layers > 0)
                        }
                        else -> error("Unsupported county bundle format")
                    }
                    val files=linkedMapOf<String,Pair<JSONObject,Boolean>>()
                    var installed=0L
                    val installedLimit = if (schema == 3) EXPANSION_INSTALLED_LIMIT else LIMIT
                    for(i in 0 until descriptions.length()) {
                        val d=descriptions.getJSONObject(i);val path=d.getString("path")
                        val id=d.getString("id")
                        require(id.matches(Regex("[a-z][a-z0-9-]{0,63}")) && path=="maps/$id.olepack")
                        require(files.put(path,d to true)==null)
                        val bytes = d.getLong("installed_bytes")
                        require(bytes in 1..LIMIT && bytes <= installedLimit-installed)
                        installed += bytes
                    }
                    for(i in 0 until extras.length()) {
                        val d=extras.getJSONObject(i);val path=d.getString("path")
                        require(path=="INSTALL.txt" || path.matches(Regex("Oregon-Land-Explorer-v[0-9.]+\\.apk")))
                        require(files.put(path,d to false)==null)
                    }
                    require(entries.map { it.name }.toSet()==files.keys+setOf("bundle.json","SHA256SUMS.txt")) { "Unlisted or missing files in county ZIP" }
                    require(zip.getEntry("SHA256SUMS.txt").size in 1..16384)
                    val required=file.length()+installed+64L*1024*1024
                    require(StatFs(stage.path).availableBytes>=required) { "Not enough free space. Keep at least ${required/1048576+1} MiB free for safe staging; existing maps were preserved." }
                    val packs=mutableListOf<File>();var total=header.size
                    for((path,description) in files) {
                        val (d,isPack)=description;val entry=zip.getEntry(path) ?: error("Missing $path")
                        val size=d.getLong("bytes");require(size in 1..384L*1024*1024 && entry.size==size)
                        val expected=d.getString("sha256");require(expected.matches(Regex("[a-f0-9]{64}")))
                        progress(if(isPack) "Checking ${packs.size+1}/${descriptions.length()}: ${File(path).name}" else "Checking ${File(path).name}")
                        val digest=MessageDigest.getInstance("SHA-256");var copied=0L
                        val target=if(isPack) File(stage,File(path).name) else null
                        val output=target?.outputStream()
                        try { zip.getInputStream(entry).use { input ->
                            val buffer=ByteArray(65536)
                            while(true) {val n=input.read(buffer);if(n<0) break;copied+=n;total+=n;require(copied<=size && total<=LIMIT);digest.update(buffer,0,n);output?.write(buffer,0,n)}
                        } } finally { output?.close() }
                        require(copied==size && digest.digest().joinToString("") { "%02x".format(it) }==expected) { "County ZIP checksum mismatch: ${File(path).name}" }
                        if(target!=null) packs.add(target)
                    }
                    return CountyBundle(stage,m,packs)
                }
            } catch(e: Exception) {stage.deleteRecursively();throw e}
        }
    }
}

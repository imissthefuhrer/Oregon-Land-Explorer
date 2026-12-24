package org.oregonlandexplorer

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

/** Immutable validated versions plus one atomically written registry. Readers never see staging. */
class PackageStore(private val context: Context) {
    private val root = File(context.filesDir,"map-packages").apply { mkdirs() }
    private val index = AtomicFile(File(root,"registry.json"))
    private fun registry(): JSONObject = if(index.baseFile.exists() || File(root,"registry.json.bak").exists()) index.openRead().bufferedReader().use { JSONObject(it.readText()) } else JSONObject()
    private fun commit(value: JSONObject) {
        val stream=index.startWrite()
        try { stream.write(value.toString().toByteArray()); index.finishWrite(stream) }
        catch(e: Exception) { index.failWrite(stream); throw e }
    }
    fun installed(): List<MapPackage> = synchronized(LOCK) {
        val r=registry()
        return r.keys().asSequence().map { id ->
            val record=r.getJSONObject(id)
            MapPackage(File(root,record.getString("current")),record.optBoolean("enabled",true)).also { pack ->
                validate(pack.directory,pack.manifest,pack.directory.list()!!.toSet(),false)
            }
        }.sortedBy { it.manifest.getString("name") }.toList()
    }
    fun installBundled(): Unit = synchronized(LOCK) {
        val installed=registry()
        for(name in context.assets.list("packs") ?: emptyArray()) {
            if(installed.has(name.removeSuffix(".olepack"))) continue
            context.assets.open("packs/$name").use { importPackage(it,true) }
        }
    }
    fun importPackage(input: InputStream, bundled: Boolean = false): MapPackage = synchronized(LOCK) { importVersion(input,bundled) }
    private fun importVersion(
        input: InputStream, bundled: Boolean = false, working: JSONObject? = null,
        maximumBytes: Long = MAX_AERIAL_DOWNLOAD
    ): MapPackage {
        val stage=File(root,".staging-${UUID.randomUUID()}").apply { mkdir() }
        try {
            val seen=HashSet<String>(); var total=0L
            ZipInputStream(input).use { zip ->
                val buffer = ByteArray(65536)
                while(true) {
                    val entry=zip.nextEntry ?: break
                    val name=entry.name
                    require(seen.size<8 && name in ALLOWED && seen.add(name) && !entry.isDirectory) { "Unexpected or duplicate package entry: $name" }
                    var size=0L
                    File(stage,name).outputStream().use { out ->
                        val memberLimit = limit(name)
                        while(true) {
                            val n=zip.read(buffer); if(n<0) break
                            size+=n;total+=n
                            require(size <= memberLimit) {
                                "$name exceeds its allowed uncompressed size of $memberLimit bytes"
                            }
                            require(total <= maximumBytes && total <= MAX_AERIAL_DOWNLOAD) {
                                "Package exceeds its allowed uncompressed total while reading $name"
                            }
                            out.write(buffer,0,n)
                        }
                        out.fd.sync()
                    }
                    zip.closeEntry()
                }
            }
            require("manifest.json" in seen) { "Missing manifest.json; choose an .olepack archive" }
            val m=JSONObject(File(stage,"manifest.json").readText())
            validate(stage,m,seen)
            require(total <= MAX_TOTAL || m.optString("kind") == "aerial") {
                "Only standalone aerial packages may exceed 512 MiB"
            }
            val id=m.getString("id")
            val revision=m.optInt("revision",1)
            val digest=sha(File(stage,"manifest.json"))
            val r=working ?: registry();val previous=r.optJSONObject(id)
            if(previous!=null) {
                val old=MapPackage(File(root,previous.getString("current")),true)
                if(sha(File(old.directory,"manifest.json"))==digest) return old
                if(bundled) return old // APK upgrades must never replace an installed region.
                require(revision>previous.optInt("max_revision",old.manifest.optInt("revision",1))) { "Update revision must be newer; installed data was preserved" }
            }
            if(previous!=null && !bundled) {
                val old=MapPackage(File(root,previous.getString("current")),true)
                if (old.kind == "aerial" || m.optString("kind") == "aerial") {
                    require(old.kind == m.optString("kind") &&
                        old.manifest.optString("county") == m.optString("county")) { "Aerial package identity changed" }
                }
                require(old.manifest.optString("identity_strategy")==m.optString("identity_strategy") && old.manifest.optString("source_namespace")==m.optString("source_namespace")) { "Package identity namespace changed; import a separately named region instead" }
                val sourceFloor=previous.optString("max_source_updated_at",old.manifest.optString("source_updated_at",""))
                if(sourceFloor.isNotEmpty() && sourceFloor!="null") {
                    val correctingProvenance=old.kind=="owners" && !OwnerDatabase.observed(old.manifest) && OwnerDatabase.observed(m)
                    if(correctingProvenance) {
                        val oldSource=JSONObject(File(old.directory,"source-metadata.json").readText())
                        val newSource=JSONObject(File(stage,"source-metadata.json").readText())
                        require((old.manifest.optBoolean("test_data") && !m.optBoolean("test_data")) ||
                            (oldSource.optString("input_sha256").matches(Regex("[a-f0-9]{64}")) && oldSource.getString("input_sha256")==newSource.getString("input_sha256"))) { "Provenance correction must preserve the original input records" }
                        require(!OwnerDatabase.orderingDate(m).isBefore(java.time.Instant.parse(sourceFloor))) { "Ownership download predates installed data" }
                    } else require(!m.isNull("source_updated_at") && !java.time.Instant.parse(m.getString("source_updated_at")).isBefore(java.time.Instant.parse(sourceFloor))) { "Update contains an older source snapshot; installed data was preserved" }
                }
                val observedFloor=previous.optString("max_owner_retrieved_utc","")
                if(observedFloor.isNotEmpty()) require(OwnerDatabase.observed(m) && !OwnerDatabase.orderingDate(m).isBefore(java.time.Instant.parse(observedFloor))) { "Update contains older ownership observations; installed data was preserved" }
                val newest=java.time.Instant.parse(previous.optString("max_extracted_at",old.manifest.getString("extracted_at")))
                require(!java.time.Instant.parse(m.getString("extracted_at")).isBefore(newest)) { "Update contains older source data; installed data was preserved" }
            }
            val destination=File(root,"$id-$revision-${digest.take(16)}")
            // An unreferenced complete version may remain after a process interruption.
            if(destination.exists()) {
                require(sha(File(destination,"manifest.json"))==digest)
                validate(destination,m,destination.list()!!.toSet())
            } else check(stage.renameTo(destination)) { "Cannot activate package" }
            val record=JSONObject().put("current",destination.name).put("enabled",previous?.optBoolean("enabled",true) ?: true)
            record.put("max_revision",maxOf(revision,previous?.optInt("max_revision",revision) ?: revision))
            record.put("max_extracted_at",m.getString("extracted_at"))
            if(!m.isNull("source_updated_at")) record.put("max_source_updated_at",m.getString("source_updated_at"))
            if(OwnerDatabase.observed(m)) record.put("max_owner_retrieved_utc",m.getString("retrieved_utc"))
            previous?.let { record.put("previous",it.getString("current")) }
            r.put(id,record);if(working==null) commit(r)
            return MapPackage(destination,record.getBoolean("enabled"))
        } finally { stage.deleteRecursively() }
    }
    /** One AtomicFile commit after every nested package validates. Interrupted staging
     * leaves the old registry intact; immutable completed files can be reused on retry. */
    fun importDownload(input: InputStream,progress: (String)->Unit = {}): Int {
        val incoming=File(context.cacheDir,"map-download-${UUID.randomUUID()}.zip")
        try {
            input.use { source -> incoming.outputStream().use { out ->
                val buffer=ByteArray(65536);var total=0L
                while(true) {val n=source.read(buffer);if(n<0) break;total+=n;require(total<=MAX_AERIAL_DOWNLOAD) { "Download exceeds the 8 GiB package limit" };out.write(buffer,0,n)}
            } }
            java.util.zip.ZipFile(incoming).use { zip ->
                if(zip.getEntry("bundle.json")==null) {
                    if (incoming.length() > MAX_TOTAL) {
                        require(zip.size() == 2 && zip.getEntry("aerial.pmtiles") != null) {
                            "Only standalone aerial packages may exceed 512 MiB"
                        }
                    }
                    require(zip.getEntry("manifest.json")!=null) { "This is a download ZIP, not a map package. Choose a county installation ZIP or extract the .olepack inside your download." }
                    progress("Validating map package…")
                    incoming.inputStream().use { importPackage(it) };return 1
                }
            }
            require(incoming.length() <= MAX_TOTAL) { "County download exceeds the 512 MiB safety limit" }
            return synchronized(LOCK) {
                CountyBundle.open(context,incoming,progress).use { bundle ->
                    val working=JSONObject(registry().toString())
                    val before=root.listFiles()?.map { it.name }?.toSet() ?: emptySet()
                    try {
                        val descriptions = bundle.manifest.getJSONArray("packages")
                        for((i,file) in bundle.packages.withIndex()) {
                            progress("Installing ${i+1}/${bundle.packages.size}: ${file.name.removeSuffix(".olepack")}")
                            try {
                                val installedBytes = descriptions.getJSONObject(i).getLong("installed_bytes")
                                file.inputStream().use { importVersion(it, false, working, installedBytes) }
                            } catch (error: IllegalArgumentException) {
                                throw IllegalArgumentException("${file.name}: ${error.message}", error)
                            }
                        }
                        bundle.validateInstalled(working,root)
                        commit(working)
                    } catch(e: Exception) {
                        // Only this transaction's uncommitted directories are disposable.
                        for(dir in root.listFiles() ?: emptyArray()) if(dir.isDirectory && dir.name !in before) dir.deleteRecursively()
                        throw e
                    }
                    progress("${bundle.packages.size}/${bundle.packages.size} county packages installed")
                    bundle.packages.size
                }
            }
        } finally { incoming.delete() }
    }
    fun enableCountyMaps(): Unit = synchronized(LOCK) {
        val r=registry()
        for(id in r.keys().asSequence().toList()) {
            val record=r.getJSONObject(id);val pack=MapPackage(File(root,record.getString("current")),true)
            if((pack.kind=="parcels" && pack.manifest.optString("identity_strategy")=="source-objectid-v1") || pack.id=="marion-outdoors" || pack.manifest.optString("source_namespace") in listOf("marion-open","marion-owner-overlay")) record.put("enabled",true)
        }
        commit(r)
    }
    fun setEnabled(id: String, enabled: Boolean): Unit = synchronized(LOCK) {
        val r=registry();val record=r.getJSONObject(id)
        val pack=MapPackage(File(root,record.getString("current")),record.optBoolean("enabled",true))
        record.put("enabled",enabled)
        if(pack.kind=="vector" && !enabled) require(hasActiveVector(r)) { "Keep at least one vector basemap enabled" }
        commit(r)
    }
    fun rollback(id: String): Unit = synchronized(LOCK) {
        val r=registry(); val record=r.getJSONObject(id)
        val old=record.getString("previous")
        val candidate=MapPackage(File(root,old),true)
        validate(candidate.directory,candidate.manifest,candidate.directory.list()!!.toSet())
        record.put("previous",record.getString("current")).put("current",old);commit(r)
    }
    fun remove(id: String): Unit = synchronized(LOCK) {
        require(id !in setOf("willamette-silver-outdoors","gervais-original-parcels")) { "Core maps are retained" }
        val r=registry()
        val record=r.getJSONObject(id)
        val pack=MapPackage(File(root,record.getString("current")),record.optBoolean("enabled",true))
        r.remove(id)
        if(pack.kind=="vector") require(hasActiveVector(r)) { "Enable another vector basemap before deleting this one" }
        // Match manifest IDs, not prefixes: deleting "gervais" must never delete "gervais-original-parcels".
        val versions=root.listFiles()?.filter { dir ->
            dir.isDirectory && runCatching { JSONObject(File(dir,"manifest.json").readText()).getString("id")==id }.getOrDefault(false)
        } ?: emptyList()
        commit(r)
        for(version in versions) {
            val derived=File(File(context.filesDir,"parcel-indexes"),sha(File(version,"manifest.json"))+".sqlite")
            check(version.deleteRecursively()) { "Package disabled but some files could not be removed" }
            if(derived.exists()) check(derived.delete()) { "Package removed but its derived index could not be removed" }
        }
    }
    private fun hasActiveVector(r: JSONObject)=r.keys().asSequence().any { id ->
        val record=r.getJSONObject(id)
        record.optBoolean("enabled",true) && MapPackage(File(root,record.getString("current")),true).kind=="vector"
    }
    fun hasPrevious(id: String)=synchronized(LOCK) { registry().getJSONObject(id).has("previous") }

    private fun validate(dir: File,m: JSONObject,seen: Set<String>, deep: Boolean=true) {
        require(m.getInt("schema_version") in 1..3) { "Unsupported package schema" }
        require(m.getString("id").matches(Regex("[a-z][a-z0-9-]{0,63}"))) { "Invalid package ID" }
        require(m.getString("name").length in 1..160 && m.optInt("revision",1)>0)
        require(m.getString("attribution").length in 1..4000)
        java.time.Instant.parse(m.getString("extracted_at")) // Reject ambiguous freshness metadata.
        if(!m.isNull("source_updated_at")) java.time.Instant.parse(m.getString("source_updated_at"))
        val kind=if(m.getInt("schema_version")==1) "legacy" else m.getString("kind")
        val b=m.getJSONArray("bbox")
        require(b.length() == 4) { "Invalid Oregon coverage bounds" }
        val west = b.getDouble(0)
        val south = b.getDouble(1)
        val east = b.getDouble(2)
        val north = b.getDouble(3)
        // Whole agency source polygons can cross the state line. Keep their
        // exact boundaries inside a bounded region that intersects Oregon.
        val minimumLatitude = if (kind == "public-land") 40.0 else 41.0
        val maximumLongitude = if (kind == "public-land") -115.0 else -116.0
        require(west >= -125.0 && east <= maximumLongitude && south >= minimumLatitude && north <= 47.0 &&
            west < east && south < north && west < -116.0 && north > 41.0) { "Invalid Oregon coverage bounds" }
        val hashes=m.getJSONObject("sha256")
        val files=hashes.keys().asSequence().toSet()
        if ("discovery.sqlite" in files) require(kind=="vector")
        require(files==seen-"manifest.json" && files.all { it in ALLOWED && it!="manifest.json" }) { "Unlisted or missing payload" }
        for(name in files) {
            val expected=hashes.getString(name)
            require(expected.matches(Regex("[a-f0-9]{64}")) && sha(File(dir,name))==expected) { "Checksum mismatch: $name" }
        }
        require(m.getInt("schema_version")!=3 || kind in listOf("parcels","public-land")) { "Schema 3 requires indexed polygons" }
        require(kind in listOf("legacy","vector","parcels","aerial","owners","public-land")) { "Unsupported package kind" }
        if(kind=="owners") {
            require(m.getInt("schema_version")==2 && files==setOf("owners.sqlite","owner-validation.json","source-metadata.json")) { "Invalid ownership payload" }
            OwnerDatabase.validate(File(dir,"owners.sqlite"),m,deep)
        }
        if(kind=="public-land") {
            require(m.getInt("schema_version")==3 && m.getString("county")=="41000")
            require(m.getString("land_relation") in listOf("surface-ownership","management","owned-or-managed","administrative"))
        }
        if(kind in listOf("legacy","parcels","public-land")) {
            require(files.containsAll(if(m.getInt("schema_version")==3) listOf("parcels.pmtiles","parcels.sqlite","source-record-hashes.json","source-metadata.json") else listOf("parcels.geojson","source-record-hashes.json","source-metadata.json")))
            if(m.getInt("schema_version")==3) {
                require(files==setOf("parcels.pmtiles","parcels.sqlite","source-record-hashes.json","source-metadata.json","parcel-validation.json"))
                require(m.getString("parcel_schema")=="oregon-parcels-v2" && (kind=="public-land" || OregonCounty.name(m.getString("county"))!=null))
                require(m.getInt("parcel_count") in 1..1000000)
                ParcelDatabase.validate(File(dir,"parcels.sqlite"),m,deep)
            } else if(deep) {
                ParcelDatabase.prepareLegacy(MapPackage(dir,true),File(context.filesDir,"parcel-indexes"))
            }
        }
        if (kind == "aerial") require(files == setOf("aerial.pmtiles")) { "Invalid aerial payload" }
        if(kind=="vector") require(m.getString("tile_schema")=="oregon-outdoor-v1") { "Unsupported outdoor tile schema" }
        if(kind in listOf("legacy","vector","aerial") || (kind in listOf("parcels","public-land") && m.getInt("schema_version")==3)) {
            val low=m.getInt("minzoom");val high=m.getInt("maxzoom");require(low in 0..high && high <= if (kind == "aerial") 22 else 18)
            val name=when(kind) { "vector" -> "basemap.pmtiles"; "parcels","public-land" -> "parcels.pmtiles"; else -> "aerial.pmtiles" }
            require(name in files)
            RandomAccessFile(File(dir,name),"r").use { f ->
                require(f.length()>=127);val header=ByteArray(127);f.readFully(header)
                require(String(header.copyOfRange(0,7),Charsets.US_ASCII)=="PMTiles" && header[7].toInt()==3) { "Invalid PMTiles v3 header" }
                val h=java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                for(offset in listOf(8,24,40,56)) { val start=h.getLong(offset);val length=h.getLong(offset+8);require(length>=0 && ((length==0L && start==0L) || (start>=127 && start<=f.length() && length<=f.length()-start))) { "Invalid PMTiles offsets" } }
                val types = when (kind) {
                    "vector", "parcels", "public-land" -> setOf(1)
                    "aerial" -> setOf(2, 3, 4) // PNG, JPEG, WebP
                    else -> setOf(3)
                }
                require(header[99].toInt() in types) { "Wrong PMTiles tile type" }
                require(header[100].toInt()==low && header[101].toInt()==high) { "PMTiles zooms disagree with manifest" }
            }
        }
    }
    companion object {
        private val LOCK=Any()
        private const val MAX_TOTAL=512L*1024*1024
        private const val MAX_AERIAL_DOWNLOAD=8L*1024*1024*1024
        private val ALLOWED=setOf("discovery.sqlite","manifest.json","basemap.pmtiles","aerial.pmtiles","parcels.geojson","parcels.pmtiles","parcels.sqlite","parcel-validation.json","source-record-hashes.json","source-metadata.json","owners.sqlite","owner-validation.json")
        private fun limit(name: String) = when(name) {
            "aerial.pmtiles" -> MAX_AERIAL_DOWNLOAD
            "manifest.json", "owner-validation.json", "parcel-validation.json" -> 128L * 1024
            "parcels.geojson" -> 64L * 1024 * 1024
            // ODF stores repaired source geometry in this audit. We only stream and hash it.
            "source-record-hashes.json" -> 32L * 1024 * 1024
            "source-metadata.json" -> 16L * 1024 * 1024
            else -> 384L * 1024 * 1024
        }
        fun sha(file: File): String {
            val digest=MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input -> val buffer=ByteArray(65536);while(true) { val n=input.read(buffer);if(n<0) break;digest.update(buffer,0,n) } }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

class MapPackage(val directory: File,val enabled: Boolean) {
    val manifest=JSONObject(File(directory,"manifest.json").readText())
    val payloadBytes: Long=directory.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
    val id: String get()=manifest.getString("id")
    val kind: String get()=if(manifest.getInt("schema_version")==1) "legacy" else manifest.getString("kind")
    fun contains(lat: Double,lon: Double): Boolean { val b=manifest.getJSONArray("bbox");return lon in b.getDouble(0)..b.getDouble(2) && lat in b.getDouble(1)..b.getDouble(3) }
    fun url(name: String)="pmtiles://file://${File(directory,name).absolutePath}"
    var legacyParcelFile: File? = null
    val tiled: Boolean get()=kind in listOf("parcels","public-land") && manifest.getInt("schema_version")==3
    val parcelFile: File get()=if(tiled) File(directory,"parcels.sqlite") else legacyParcelFile ?: error("Legacy parcel index is not ready")
}

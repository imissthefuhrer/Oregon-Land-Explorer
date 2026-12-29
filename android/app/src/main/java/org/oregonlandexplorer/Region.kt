package org.oregonlandexplorer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection

/** Continuous base coverage and independent parcel coverage are intentionally different. */
class Region(private val context: Context) {
    val store=PackageStore(context)
    internal val discovery:Discovery
    val packages: List<MapPackage>
    val manifest: JSONObject
    val parcelPackages: List<MapPackage>
    private val aerialPackages: List<MapPackage>
    val aerialLayerIds: List<String> get() = aerialPackages.map { aerialLayerId(it) }
    private fun aerialLayerId(pack: MapPackage) = "aerial-${pack.id}"
    val ownerPackages: List<MapPackage>
    val publicLandPackages: List<MapPackage>
    val publicLandLayerIds: List<String> get() = publicLandPackages.flatMap {
        listOf("public-land-fill-${it.id}", "public-land-line-${it.id}")
    }
    val previousPackageIds: Set<String>
    private val localSources=HashMap<Pair<String,String>,LocalTiles.Archive>()
    private fun tileSource(pack: MapPackage,name: String,type: String)=LocalTiles.source(localSources.getValue(pack.id to name),type)
    private val routes = synchronized(Region::class.java) {
        val file=java.io.File(context.filesDir,"routes-0150.pmtiles")
        if(!file.exists()) {
            val temp=java.io.File(file.path+".part")
            context.resources.openRawResource(R.raw.routes).use { input ->
                temp.outputStream().use { input.copyTo(it) }
            }
            check(temp.renameTo(file))
        }
        LocalTiles.register(file)
    }
    private val styleTemplate=context.assets.open("outdoor-style.json").bufferedReader().use { it.readText() }
    val legacyPackages: List<MapPackage> get()=parcelPackages.filter { !it.tiled }
    val parcelLayerIds: List<String> get()=listOf("parcel-fill","parcel-line")+parcelPackages.filter { it.tiled }.flatMap { listOf("parcel-fill-${it.id}","parcel-line-${it.id}") }
    private val overview = OregonOverview(context)
    private val base: MapPackage
    private val bases: List<MapPackage>
    private val countyInfo by lazy {
        runCatching { context.assets.open("county-catalog.json").bufferedReader().use { JSONObject(it.readText()) } }.getOrNull()
    }
    private val countyBoundary by lazy {
        runCatching { context.assets.open("county-boundary.json").bufferedReader().use { JSONObject(it.readText()).getJSONArray("features").getJSONObject(0).getJSONObject("geometry") } }.getOrNull()
    }
    init {
        store.installBundled()
        packages=store.installed()
        discovery=Discovery(context,packages)
        previousPackageIds=packages.filter { store.hasPrevious(it.id) }.map { it.id }.toSet()
        val active=packages.filter { it.enabled }
        val vectors=active.filter { it.kind=="vector" }
        // A county archive supersedes covered corridor rendering, while leaving
        // installed data and enable settings intact for rollback/removal.
        bases=vectors.filter { candidate -> vectors.none { other ->
            if(other.id==candidate.id) false else {
                val b=candidate.manifest.getJSONArray("bbox");val o=other.manifest.getJSONArray("bbox")
                val covers=o.getDouble(0)<=b.getDouble(0) && o.getDouble(1)<=b.getDouble(1) && o.getDouble(2)>=b.getDouble(2) && o.getDouble(3)>=b.getDouble(3)
                covers && (o.toString()!=b.toString() || other.id<candidate.id)
            }
        } }
        base=bases.firstOrNull() ?: error("Enable an installed vector basemap")
        parcelPackages=active.filter { it.kind in listOf("parcels","legacy") }
        // Low-resolution coverage stays visible below more detailed packages.
        // Transparent edges and missing tiles reveal the next available layer.
        aerialPackages = active.filter { it.kind == "aerial" || it.kind == "legacy" }
            .sortedWith(compareBy({ it.manifest.getInt("maxzoom") },
                { it.manifest.optString("imagery_capture_date") }, { it.id }))
        ownerPackages=active.filter { it.kind=="owners" }
        publicLandPackages=active.filter { it.kind=="public-land" }
        for(pack in active) {
            val names=when(pack.kind) {
                "vector" -> listOf("basemap.pmtiles")
                "aerial", "legacy" -> listOf("aerial.pmtiles")
                "parcels","public-land" -> if(pack.tiled) listOf("parcels.pmtiles") else emptyList()
                else -> emptyList()
            }
            for(name in names) localSources[pack.id to name]=LocalTiles.register(java.io.File(pack.directory,name))
        }
        for(pack in legacyPackages) pack.legacyParcelFile=ParcelDatabase.prepareLegacy(pack,java.io.File(context.filesDir,"parcel-indexes"))
        manifest=JSONObject(base.manifest.toString()).put("parcel_count",parcelPackages.sumOf { it.manifest.getInt("parcel_count") })
        parcelPackages.firstOrNull()?.manifest?.optJSONObject("selection_test")?.let { manifest.put("selection_test",it) }
    }
    /** Resolve identity freshness BEFORE the exact hit test, so moved newer parcels
     * cannot resurrect a stale boundary from an overlapping older region. */
    fun select(latitude: Double, longitude: Double): List<Feature> {
        if(!containsParcel(latitude,longitude)) return emptyList()
        val ordered = parcelPackages.sortedWith(ParcelDuplicates.sourceOrder)
        val keys = ordered.filter { it.contains(latitude, longitude) }.flatMap { pack ->
            ParcelDatabase.candidates(pack, latitude, longitude).map { pack.manifest.optString("parcel_source") to it }
        }.toSet()
        require(keys.size <= 256) { "Too many overlapping parcel candidates" }
        var selectedBytes = 0
        val hits = keys.mapNotNull { (source, key) ->
            val record = ordered.firstNotNullOfOrNull { pack ->
                if (pack.manifest.optString("parcel_source") == source) {
                    ParcelDatabase.lookup(pack, key)?.let { ParcelRecord(pack, it) }
                } else null
            }
            record?.takeIf { ParcelDatabase.contains(it.feature, latitude, longitude) }?.also {
                selectedBytes += it.feature.toJson().length
                require(selectedBytes <= 8 * 1024 * 1024) { "Selected overlapping parcels exceed the detail budget; inspect source data" }
            }
        }
        return ParcelDuplicates.groups(hits).map { records ->
            val (pack, feature) = records.first()
            feature.addStringProperty("source_extracted_at", pack.manifest.getString("extracted_at"))
            feature.addStringProperty("source_package", pack.manifest.getString("name"))
            pack.manifest.optString("parcel_source").takeIf { it.isNotEmpty() }?.let {
                feature.addStringProperty("parcel_source", it)
            }
            OwnerDatabase.enrich(feature, ownerPackages)
            ParcelDuplicates.retainAttributes(feature, records.drop(1))
            feature
        }
    }
    internal fun publicLandAt(latitude: Double, longitude: Double): List<PublicLandHit> = buildList {
        for (pack in publicLandPackages.filter { it.contains(latitude, longitude) }) {
            ParcelDatabase.visitHits(pack, latitude, longitude) { key, properties, _, boundary ->
                add(PublicLandHit(pack, key, JSONObject(properties),
                    ParcelDatabase.interior(boundary, latitude, longitude)))
            }
        }
    }.sortedWith(compareByDescending<PublicLandHit> { it.hasExplicitFeeTitle }
        .thenByDescending { it.owner != null }.thenBy { it.label }.thenBy { it.key })

    fun legacyViewport(bounds: DoubleArray): FeatureCollection {
        val unique=LinkedHashMap<String,Feature>();var bytes=0
        for(pack in legacyPackages.sortedBy { java.time.Instant.parse(it.manifest.getString("extracted_at")) }) {
            for(f in ParcelDatabase.viewport(pack,bounds)) {
                bytes+=f.toJson().length
                require(unique.size<1000 && bytes<=2*1024*1024) { "Parcel view is dense; zoom in or import the updated parcel package" }
                unique[f.getStringProperty("parcel_key")]=f
            }
        }
        return FeatureCollection.fromFeatures(unique.values.toList())
    }
    // The aggregate manifest describes the default Home view, not the camera.
    // Use the same enabled sources as style(), including overlapping rectangles.
    private val countyShapes=run {
        val all=JSONObject(context.assets.open("overview/counties.geojson").bufferedReader().use { it.readText() }).getJSONArray("features")
        (0 until all.length()).mapNotNull { i ->
            val f=all.getJSONObject(i)
            val g=f.getJSONObject("geometry")
            if(g.getString("type")=="Point") null else
                OregonCounty.name(f.getJSONObject("properties").getString("fips"))?.let { name -> name to g }
        }
    }
    private var lastCenter:Pair<Double,Double>?=null
    private var centerName:String?=null
    fun centerCounty(lat:Double,lon:Double):String? {
        val key=lat to lon
        if(key!=lastCenter) {
            centerName=countyShapes.firstOrNull { ParcelDatabase.containsGeometry(it.second,lat,lon) }?.first
            lastCenter=key
        }
        return centerName
    }
    fun outdoorStatus(point:org.maplibre.android.geometry.LatLng,bounds:org.maplibre.android.geometry.LatLngBounds,zoom:Double):String {
        val active=bases.filter { zoom>=it.manifest.getInt("minzoom") }
        val count=active.count {
            val b=it.manifest.getJSONArray("bbox")
            b.getDouble(0)<=bounds.longitudeEast && b.getDouble(2)>=bounds.longitudeWest &&
                b.getDouble(1)<=bounds.latitudeNorth && b.getDouble(3)>=bounds.latitudeSouth
        }
        val local=active.filter { it.contains(point.latitude,point.longitude) }
        val partial=local.none { it.contains(bounds.latitudeNorth,bounds.longitudeEast) &&
            it.contains(bounds.latitudeSouth,bounds.longitudeWest) }
        return when {
            local.isEmpty() -> "Outside local bounds"
            count>1 -> "$count outdoor maps overlap view"
            partial -> "Partial outdoor coverage"
            else -> "Outdoor coverage"
        }
    }
    fun contains(latitude: Double,longitude: Double)=bases.any { it.contains(latitude,longitude) }
    fun containsParcel(latitude: Double,longitude: Double): Boolean {
        if(parcelPackages.any { it.contains(latitude,longitude) }) return true
        val metadata=countyInfo ?: return false
        val catalog=metadata.getJSONArray("packages")
        metadata.optJSONArray("county_bbox")?.let { b ->
            if(longitude !in b.getDouble(0)..b.getDouble(2) || latitude !in b.getDouble(1)..b.getDouble(3)) return false
        }
        val ids=parcelPackages.map { it.id }.toSet()
        val entries=(0 until catalog.length()).map { catalog.getJSONObject(it) }
        val all=entries.isNotEmpty() && entries.all { it.getString("id") in ids }
        val assigned=entries.any { e ->
            val b=e.getJSONArray("partition_bbox")
            e.getString("id") in ids && longitude in b.getDouble(0)..b.getDouble(2) && latitude in b.getDouble(1)..b.getDouble(3)
        }
        if(!all && !assigned) return false
        return countyBoundary?.let { ParcelDatabase.containsGeometry(it,latitude,longitude) } ?: false
    }
    fun aerialStartsAtZoom(latitude: Double, longitude: Double): Int? = aerialPackages
        .filter { pack ->
            pack.contains(latitude, longitude) && (pack.manifest.optJSONObject("coverage_geometry")?.let {
                runCatching { ParcelDatabase.containsGeometry(it, latitude, longitude) }.getOrDefault(false)
            } ?: true)
        }
        .minOfOrNull { it.manifest.getInt("minzoom") }

    fun style(aerial: Boolean=false): String {
        val style=JSONObject(styleTemplate)
        val sources = style.getJSONObject("sources")
        val overviewStyle = overview.style(packages)
        val overviewSources = overviewStyle.getJSONObject("sources")
        for (id in overviewSources.keys()) sources.put(id, overviewSources.getJSONObject(id))

        val original = style.getJSONArray("layers")
        val layers = JSONArray()
        style.put("layers", layers)
        val overviewLayers = overviewStyle.getJSONArray("layers")
        fun addOverviewLayers(first: Int, end: Int) {
            for (i in first until end) {
                val originalLayer=overviewLayers.getJSONObject(i)
                layers.put(originalLayer)
                if (i in 2..4) {
                    val fallback=JSONObject(originalLayer.toString())
                    fallback.put("id","fallback-"+originalLayer.getString("id"))
                    fallback.put("minzoom",fallback.remove("maxzoom"))
                    fallback.getJSONObject("paint").remove("line-opacity")
                    fallback.put("layout",JSONObject().put("visibility","none"))
                    layers.put(fallback)
                }
            }
        }
        val regionalSources = bases.mapIndexed { index, pack ->
            val id = if (index == 0) "outdoors" else "outdoors-${index - 1}"
            id.also { sources.put(it, tileSource(pack, "basemap.pmtiles", "vector")) }
        }
        for (i in 0 until original.length()) {
            val layer = original.getJSONObject(i)
            if(layer.getString("id")=="trails") continue
            if(layer.getString("id")=="tracks") layer.getJSONObject("paint").remove("line-dasharray")
            // Every land layer sits below the ocean and inland water polygons.
            when (layer.getString("id")) {
                "land" -> addOverviewLayers(0, 1)
                "water" -> addOverviewLayers(1, 3)
                "streams" -> addOverviewLayers(3, 4)
                "road-casing" -> addOverviewLayers(4, 5)
                "road-labels" -> addOverviewLayers(5, overviewLayers.length()-2)
            }
            if (layer.optString("source") != "outdoors") {
                layers.put(layer)
                continue
            }
            for ((index, source) in regionalSources.withIndex()) {
                val copy = JSONObject(layer.toString()).put("source", source)
                if (index != 0) copy.put("id", layer.getString("id") + "-${index - 1}")
                layers.put(copy)
            }
        }
        for (pack in aerialPackages) {
            val source = aerialLayerId(pack)
            sources.put(source, tileSource(pack, "aerial.pmtiles", "raster"))
            layers.put(JSONObject().put("id", source).put("type", "raster").put("source", source)
                .put("minzoom", pack.manifest.getInt("minzoom"))
                .put("layout", JSONObject().put("visibility", if (aerial) "visible" else "none"))
                .put("paint", JSONObject().put("raster-fade-duration", 0)))
        }
        for(pack in publicLandPackages) {
            val source = "public-land-${pack.id}"
            style.getJSONObject("sources").put(source,tileSource(pack,"parcels.pmtiles","vector"))
            val relation = pack.manifest.getString("land_relation")
            val color = publicLandColor(relation)
            layers.put(JSONObject().put("id","public-land-fill-${pack.id}")
                .put("type","fill").put("source",source).put("source-layer","parcels")
                .put("paint",JSONObject().put("fill-color",color).put("fill-opacity",if(relation=="administrative") 0 else 0.16)))
            layers.put(JSONObject().put("id","public-land-line-${pack.id}")
                .put("type","line").put("source",source).put("source-layer","boundaries")
                .put("paint",JSONObject().put("line-color",color).put("line-width",1.2)))
        }
        for(pack in parcelPackages.filter { it.tiled }) {
            val source="parcels-${pack.id}"
            style.getJSONObject("sources").put(source,tileSource(pack,"parcels.pmtiles","vector"))
            layers.put(JSONObject().put("id","parcel-fill-${pack.id}").put("type","fill").put("source",source).put("source-layer","parcels").put("minzoom",12)
                .put("paint",JSONObject().put("fill-color","#ffb547").put("fill-opacity",0.025)))
            layers.put(JSONObject().put("id","parcel-line-${pack.id}").put("type","line").put("source",source).put("source-layer","boundaries").put("minzoom",12)
                .put("paint",JSONObject().put("line-color","#956c39").put("line-opacity",0.6).put("line-width",0.85)))
        }
        sources.put("routes",LocalTiles.source(routes,"vector"))
        val paths=JSONArray(context.resources.openRawResource(R.raw.route_layers).bufferedReader().use { it.readText() })
        for(i in 0 until paths.length()) layers.put(paths.getJSONObject(i))
        return style.toString()
    }
}

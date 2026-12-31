package org.oregonlandexplorer

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PointF
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.net.Uri
import org.json.JSONObject
import androidx.activity.result.contract.ActivityResultContracts
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.maplibre.android.constants.MapLibreConstants
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.maps.*
import org.maplibre.android.style.layers.*
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point

class MainActivity : AppCompatActivity(), LocationListener {
    private val snowFile by lazy { java.io.File(filesDir,"snodas.bin") }
    private var snowVisible = false
    private var opacity = 52
    private fun applySnow(style: Style) {
        val data = Snow.current
        val previous = style.getLayerAs<RasterLayer>("snow")
        if(previous!=null && previous.sourceId != data?.key) {
            val id = previous.sourceId
            style.removeLayer("snow")
            style.removeSource(id)
        }
        if(data==null) return
        if(style.getLayer("snow")==null) {
            val tiles = org.maplibre.android.style.sources.TileSet("2.1.0",
                "https://tiles.oregon-land-explorer.invalid/${data.key}/{z}/{x}/{y}")
            tiles.setMaxZoom(11f)
            style.addSource(org.maplibre.android.style.sources.RasterSource(data.key,tiles,256))
            val target = if(style.layers.none { it.id.startsWith("aerial-") }) style.getLayer("road-casing")
                else style.layers.firstOrNull { it.id.startsWith("public-land-") || it.id.startsWith("parcel-") || it.id=="park-labels" }
            style.addLayerBelow(RasterLayer("snow",data.key).withProperties(
                rasterResampling("nearest"),rasterFadeDuration(0f)),target?.id ?: "parcel-fill")
        }
        style.getLayer("snow")?.setProperties(rasterOpacity(opacity/100f),
            visibility(if(snowVisible) Property.VISIBLE else Property.NONE))
    }

    private fun snowOptions(options:LinearLayout) {
        val toggle = CheckBox(this).apply {
            minHeight=48.dp
            text="Snow depth"
            isChecked=snowVisible
            setOnCheckedChangeListener { _,on ->
                snowVisible=on
                basemapPreferences.edit().putBoolean("snow",on).apply()
                map?.style?.let { applySnow(it) }
            }
        }
        options.addView(toggle)
        val info=TextView(this).apply { setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE) }
        options.addView(info)
        fun update() {
            info.text=listOf(Snow.current?.status() ?: "No offline snow data",Snow.message).joinToString("\n")
        }
        update()
        options.addView(Button(this).apply {
            isAllCaps=false
            letterSpacing=0f
            text="Refresh snow data"
            setOnClickListener {
                if(Snow.busy.compareAndSet(false,true)) {
                    Snow.message="Downloading daily SNODAS…"
                    update()
                    val file=snowFile
                    Thread {
                        Snow.message=try {
                            Snow.refresh(file) { stage ->
                                Snow.message=stage
                                runOnUiThread { if(!isDestroyed) update() }
                            }
                        } catch(e:Exception) {
                            Log.e("SnowRefresh",Snow.message,e)
                            val backup=Snow.current==null && runCatching {
                                resources.openRawResource(R.raw.snow_backup).use {
                                    Snow.installCompact(it,file) {}
                                }
                            }.isSuccess
                            Snow.failure(e) + when {
                                backup -> " · using bundled snapshot, retry online"
                                Snow.current!=null -> " · saved data retained"
                                else -> " · no data"
                            }
                        }
                        Snow.busy.set(false)
                        runOnUiThread {
                            if(!isDestroyed) {
                                update()
                                map?.style?.let { applySnow(it) }
                                Toast.makeText(this@MainActivity,Snow.message,Toast.LENGTH_LONG).show()
                            }
                        }
                    }.start()
                }
            }
        })
        val label=TextView(this).apply { text="Opacity $opacity%" }
        options.addView(label)
        options.addView(SeekBar(this).apply {
            contentDescription="Snow opacity"
            minHeight=48.dp
            max=75
            progress=opacity
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar:SeekBar,v:Int,user:Boolean) {
                    opacity=v
                    label.text="Opacity $v%"
                    map?.style?.getLayer("snow")?.setProperties(rasterOpacity(v/100f))
                }
                override fun onStartTrackingTouch(bar:SeekBar) {}
                override fun onStopTrackingTouch(bar:SeekBar) {
                    basemapPreferences.edit().putInt("snowOpacity",opacity).apply()
                }
            })
        })
        snowScale(options)
    }
    private fun snowScale(options:LinearLayout) {
        Snow.depthLabels.forEachIndexed { i,name ->
            options.addView(TextView(this).apply {
                text=name
                compoundDrawablePadding=10.dp
                setCompoundDrawables(GradientDrawable().apply {
                    setColor(Snow.colors[i])
                    setStroke(1.dp,Color.GRAY)
                    setBounds(0,0,30.dp,16.dp)
                },null,null,null)
            })
        }
        options.addView(TextView(this).apply {
            text="NOAA SNODAS · ~1 km regional model. Trail and road conditions may differ."
        })
    }
    lateinit var mapView: MapView
    var map: MapLibreMap? = null
    var region: Region? = null
    @Volatile var ready = false
    private lateinit var status: TextView
    private lateinit var locationStatus: TextView
    private lateinit var propertySheet: PropertySheet
    private var discoveryCamera: org.maplibre.android.camera.CameraPosition? = null
    private var discoveryGps: Location? = null
    private lateinit var selectionBack: OnBackPressedCallback
    private var parcelVisible = true
    private var publicLandVisible = true
    private var aerialVisible = false
    private val basemapPreferences by lazy { getSharedPreferences("map-display", MODE_PRIVATE) }
    private lateinit var layersButton: Button
    private var importing = false
    private fun parcelWorker()=java.util.concurrent.ThreadPoolExecutor(1,1,0L,java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(1),java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy())
    private val parcelWork=parcelWorker()
    // A compatibility viewport refresh must never discard a queued property tap.
    private val legacyWork=parcelWorker()
    private var parcelGeneration=0L
    private var viewportGeneration=0L
    private var parcelLoadNote=""
    @Volatile var lastSelectionMs=0L
    private var prefetchConfigured = false
    private var rendererResumed = false
    private var resumedAt = 0L
    private var lastFrameAt = 0L
    private var lastCompleteFrameAt = 0L
    private var expectedFrameAfter = 0L
    private var nextGpsSummary = 0L
    private var gpsFixCount = 0
    private val checkRender = Runnable {
        if (rendererResumed && ready && lastCompleteFrameAt < expectedFrameAfter) {
            logMap("no complete frame after resume or camera change")
        }
    }
    @Volatile var mapReadyMs=0L
    private val launchedAt=android.os.SystemClock.elapsedRealtime()
    private var destroyed=false
    private val importer = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if(uris.isNotEmpty()) importDocuments(uris)
    }
    private var fix: Location? = null
    private var recenterOnFix = false
    private var networkRegistered = false
    private val locations by lazy { getSystemService(LocationManager::class.java) }
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { runOnUiThread { updateStatus() } }
        override fun onLost(network: Network) { runOnUiThread { updateStatus() } }
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { runOnUiThread { updateStatus() } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        searchTerm=savedInstanceState?.getString("lastQuery").orEmpty()
        if(Snow.current==null && snowFile.exists()) Snow.current=runCatching { Snow(snowFile) }.getOrNull()
        snowVisible=basemapPreferences.getBoolean("snow",false)
        opacity=basemapPreferences.getInt("snowOpacity",52)
        aerialVisible = basemapPreferences.getBoolean("aerial", false)
        LocalTiles.install()
        MapLibre.getInstance(this)
        // Only the in-process local transport uses virtual HTTPS URLs. This
        // signals that local files are available; Android connectivity stays offline.
        MapLibre.setConnected(true)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(22,59,44)) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        mapView = MapView(this)
        mapView.onCreate(savedInstanceState)
        val mapFrame = CoordinatorLayout(this)
        mapFrame.addView(mapView, CoordinatorLayout.LayoutParams(-1, -1))
        labels=DiscoveryLabels(this)
        mapFrame.addView(labels,CoordinatorLayout.LayoutParams(-1,-1))
        root.addView(mapFrame, LinearLayout.LayoutParams(-1,0,1f))
        mapControls(mapFrame,root)
        mapView.setOnTouchListener { _,event ->
            if(event.actionMasked==android.view.MotionEvent.ACTION_DOWN) startupUntil=0
            false
        }
        selectionBack = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if(discoveryCamera!=null) leaveDiscovery() else clearSelection()
            }
        }
        onBackPressedDispatcher.addCallback(this, selectionBack)
        propertySheet = PropertySheet(this, mapFrame, ::clearSelection)
        setContentView(root)
        mapView.getMapAsync { loaded ->
            map = loaded
            labels.map=loaded
            loaded.addOnCameraMoveListener { labels.postInvalidateOnAnimation() }
            loaded.uiSettings.isLogoEnabled = false
            loaded.uiSettings.isAttributionEnabled = false // Full source attribution lives in the Info sheet.
            // The camera can overzoom both imagery and parcel tiles.
            loaded.setMaxZoomPreference(24.0)
            loaded.addOnCameraMoveStartedListener { reason ->
                // Camera moves initiated by the app (including sheet placement)
                // must not discard an exact tap queued for the current map.
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) parcelGeneration++
                viewportGeneration++
                expectFrame()
            }
            loaded.addOnCameraIdleListener { updateStatus();loadLegacyViewport();refreshLabels() }
            mapView.addOnDidFailLoadingMapListener { logMap("MapLibre style load failed", warning = true) }
            mapView.addOnDidFinishRenderingFrameListener { fully, _, _ ->
                if (rendererResumed && !destroyed) {
                    lastFrameAt = SystemClock.elapsedRealtime()
                    if (fully && ready) {
                        lastCompleteFrameAt = lastFrameAt
                        if (mapReadyMs == 0L) mapReadyMs = lastFrameAt - launchedAt
                        if (!prefetchConfigured) {
                            prefetchConfigured = true
                            // Apply once outside the native render callback. Keep the native tile cache.
                            mapView.post { if (!destroyed) loaded.setPrefetchZoomDelta(PARCEL_PREFETCH_ZOOM_DELTA) }
                        }
                    }
                }
            }
            loaded.addOnMapClickListener { point ->
                labels.selected=null
                loaded.style?.getSourceAs<GeoJsonSource>("destination")?.setGeoJson(EMPTY_SELECTION)
                selectParcel(point)
            }
            loaded.addOnMapLongClickListener { point ->
                if(!snowVisible) selectParcel(point) else {
                    val data=Snow.current
                    val mm=data?.mm(point.latitude,point.longitude) ?: -9999
                    val depth=when { mm<0 -> "No data"; mm==0 -> "No snow (0 in)"; mm<3 -> "Trace (<0.1 in)"; else -> "%.1f in".format(mm/25.4) }
                    sheet("Modeled snow depth","$depth · %.4f, %.4f".format(point.latitude,point.longitude)+"\n"+(data?.status() ?: "Refresh in Layers")+"\nNOAA SNODAS · regional estimate, not trail or road conditions.")
                    true
                }
            }
            Thread {
                try {
                    val installed = Region(this)
                    runOnUiThread { if(!destroyed) {
                        loadMap(installed, resetCamera = savedInstanceState?.getBoolean(MapLibreConstants.STATE_HAS_SAVED_STATE) != true)
                    } }
                } catch (error: Exception) {
                    runOnUiThread { if (!destroyed) status.text = "Map installation failed: ${error.message}" }
                }
            }.start()
        }
    }

    private fun loadMap(installed: Region, resetCamera: Boolean = true) {
        ready=false
        LocalTiles.lastError=null
        discoveryCamera=null
        discoveryGps=null
        clearSelection()
        viewportGeneration++
        val camera=map?.cameraPosition
        map?.setStyle(Style.Builder().fromJson(installed.style(aerialVisible)).apply {
            MapTextures.tiles.forEach { (id,image) -> withImage(id,image) }
        }) { style ->
            style.addSource(GeoJsonSource("parcels", FeatureCollection.fromFeatures(arrayOf<Feature>())))
            style.addLayer(FillLayer("parcel-fill", "parcels").apply {
                minZoom = LEGACY_PARCEL_ZOOM
                setProperties(fillColor("#ffb547"), fillOpacity(0.025f))
            })
            style.addLayer(LineLayer("parcel-line", "parcels").apply {
                minZoom = LEGACY_PARCEL_ZOOM
                setProperties(lineColor("#956c39"), lineOpacity(.6f), lineWidth(.85f))
            })
            style.addSource(GeoJsonSource("selection", EMPTY_SELECTION, GeoJsonOptions().withTolerance(0f)))
            style.addLayer(FillLayer("selected-fill", "selection").withProperties(fillColor(SELECTION_COLOR), fillOpacity(0.27f)))
            style.addLayer(LineLayer("selected-halo", "selection").withProperties(
                lineColor("#514700"), lineWidth(6f), lineJoin(Property.LINE_JOIN_ROUND)))
            style.addLayer(LineLayer("selected-line", "selection").withProperties(
                lineColor(SELECTION_COLOR), lineWidth(3.5f), lineJoin(Property.LINE_JOIN_ROUND)))
            // Keep the exact tap visible when its polygon is smaller than a screen pixel.
            style.addSource(GeoJsonSource("selection-tap", EMPTY_SELECTION))
            style.addLayer(CircleLayer("selected-point", "selection-tap").withProperties(
                circleColor(SELECTION_COLOR), circleRadius(4f), circleStrokeColor("#514700"), circleStrokeWidth(1.5f)))
            labels.selected=null
            style.addSource(GeoJsonSource("destination",EMPTY_SELECTION))
            style.addLayer(CircleLayer("destination-ring","destination").withProperties(
                circleRadius(10f),circleColor("#c73350"),circleStrokeWidth(3f),circleStrokeColor("#ffffff")))
            style.addSource(GeoJsonSource("gps", FeatureCollection.fromFeatures(arrayOf<Feature>())))
            style.addLayer(CircleLayer("gps-dot", "gps").withProperties(circleColor("#298cff"),circleRadius(8f),circleStrokeColor("#ffffff"),circleStrokeWidth(3f)))
            applySnow(style)
            for(name in installed.parcelLayerIds) style.getLayer(name)?.setProperties(visibility(if(parcelVisible) Property.VISIBLE else Property.NONE))
            for(name in installed.publicLandLayerIds) style.getLayer(name)?.setProperties(
                visibility(if(publicLandVisible) Property.VISIBLE else Property.NONE))
            fallbackVisible=false
            region = installed
            ready = true
            applyBasemap()
            if(resetCamera) initialCamera() else if (camera != null && map?.cameraPosition != camera) {
                map?.moveCamera(CameraUpdateFactory.newCameraPosition(camera))
            }
            fix?.let { renderLocation(it) }
            expectFrame()
            logMap("style ready")
            updateStatus();loadLegacyViewport();refreshLabels()
        }
    }

    fun selectParcel(point: LatLng): Boolean {
        val installed = region ?: return false
        if(!ready) return false
        val inspectLand = publicLandVisible && installed.publicLandPackages.any { it.contains(point.latitude,point.longitude) }
        val recreation = RecreationEvidence.nearby(point)

        clearSelection()
        val inspectParcels = parcelVisible
        val generation=++parcelGeneration
        val started=android.os.SystemClock.elapsedRealtime()
        parcelWork.execute {
            try {
                val features = if(inspectParcels) installed.select(point.latitude,point.longitude) else emptyList()
                for (feature in features) if (feature.assessorAcres() == null) {
                    calculatedAcres(feature.geometry())?.let { feature.addNumberProperty("calculated_acres", it) }
                }
                // Shading is a display preference. Enabled evidence still informs a parcel lookup.
                val land = if(inspectLand || features.isNotEmpty()) installed.publicLandAt(point.latitude,point.longitude) else emptyList()
                val parcelInterior = if (land.any { it.title.name != null }) features.map {
                    ParcelDatabase.interior(org.json.JSONObject(it.geometry()!!.toJson()), point.latitude, point.longitude)
                } else emptyList()
                val firstLandGeometry = if (features.isEmpty()) land.firstOrNull()?.let {
                    ParcelDatabase.geometry(it.pack, it.key)
                } else null
                runOnUiThread {
                    if(destroyed || generation!=parcelGeneration || region!==installed) return@runOnUiThread
                    lastSelectionMs=android.os.SystemClock.elapsedRealtime()-started
                    when {
                        firstLandGeometry != null -> showSelection(point, firstLandGeometry, land = land, selectedLand = land.first())
                        features.isEmpty() && recreation != null -> showSelection(point, null, land = land)
                        features.isEmpty() -> showSelection(point,null,land=land)
                        features.size>1 -> AlertDialog.Builder(this).setTitle("Overlapping parcels")
                            .setItems(features.map { feature ->
                                listOfNotNull(feature.field("OWNERNAME") ?: feature.field("REPORTED_OWNERNAME") ?: feature.field("TAXLOT"),
                                    feature.field("source_package")).joinToString(" · ")
                            }.toTypedArray()) { _, index ->
                                if (generation == parcelGeneration) {
                                    val selected = features[index]
                                    showSelection(point, selected.geometry()!!, selected, land, parcelInterior = parcelInterior.getOrElse(index) { true })
                                }
                            }.show()
                        else -> showSelection(point, features.first().geometry()!!, features.first(), land,
                            parcelInterior = parcelInterior.firstOrNull() ?: true)
                    }
                }
            } catch(error: Exception) {
                runOnUiThread { if(!destroyed && generation==parcelGeneration) sheet("Property lookup failed",error.message ?: "Cannot read installed parcel database") }
            }
        }
        return true
    }

    private fun loadLegacyViewport() {
        val installed=region ?: return
        if(!ready || installed.legacyPackages.isEmpty()) return
        val generation=++viewportGeneration
        val bounds=map?.projection?.visibleRegion?.latLngBounds ?: return
        val empty=FeatureCollection.fromFeatures(arrayOf<Feature>())
        if(!parcelVisible || (map?.cameraPosition?.zoom ?: 0.0)<LEGACY_PARCEL_ZOOM) {
            map?.style?.getSourceAs<GeoJsonSource>("parcels")?.setGeoJson(empty)
            return
        }
        val dx=(bounds.longitudeEast-bounds.longitudeWest)*LEGACY_PREFETCH_MARGIN
        val dy=(bounds.latitudeNorth-bounds.latitudeSouth)*LEGACY_PREFETCH_MARGIN
        val b=doubleArrayOf(bounds.longitudeWest-dx,bounds.latitudeSouth-dy,bounds.longitudeEast+dx,bounds.latitudeNorth+dy)
        legacyWork.execute {
            try {
                val features=installed.legacyViewport(b)
                runOnUiThread {
                    if(!destroyed && generation==viewportGeneration && region===installed) {
                        map?.style?.getSourceAs<GeoJsonSource>("parcels")?.setGeoJson(features)
                        parcelLoadNote="";updateStatus()
                    }
                }
            } catch(error: Exception) {
                runOnUiThread {
                    if(!destroyed && generation==viewportGeneration && region===installed) {
                        map?.style?.getSourceAs<GeoJsonSource>("parcels")?.setGeoJson(empty)
                        parcelLoadNote=" · ${error.message}";updateStatus()
                    }
                }
            }
        }
    }

    private var hiddenDuplicates = emptyMap<String, Set<String>>()

    private fun updateDuplicateFilters(style: Style, exclusions: Map<String, Set<String>>) {
        for (source in hiddenDuplicates.keys + exclusions.keys) {
            val filter = exclusions[source]?.map { key ->
                Expression.neq(
                    Expression.get("parcel_key"),
                    Expression.literal(key)
                )
            }?.toTypedArray()
            val visible = if (filter == null) Expression.literal(true)
                else Expression.all(*filter)
            style.getLayerAs<FillLayer>("parcel-fill$source")?.setFilter(visible)
            style.getLayerAs<LineLayer>("parcel-line$source")?.setFilter(visible)
        }
        hiddenDuplicates = exclusions
    }

    private fun leaveDiscovery() {
        val original=discoveryCamera ?: return
        val latest=runCatching {
            if(!locations.isProviderEnabled(LocationManager.GPS_PROVIDER)) return@runCatching null
            val cached=runCatching { locations.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()
            listOfNotNull(discoveryGps,fix,cached).filter {
                usableGps(it) && it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0
            }.maxByOrNull { it.elapsedRealtimeNanos }
        }.getOrNull()
        discoveryCamera=null
        discoveryGps=null
        recenterOnFix=false
        startupUntil=0
        clearSelection()
        labels.selected=null
        map?.style?.getSourceAs<GeoJsonSource>("destination")?.setGeoJson(EMPTY_SELECTION)
        val target=if(latest==null) original else org.maplibre.android.camera.CameraPosition.Builder(original)
            .target(LatLng(latest.latitude,latest.longitude)).build()
        map?.moveCamera(CameraUpdateFactory.newCameraPosition(target))
    }

    private fun clearSelection() {
        parcelGeneration++
        selectionBack.isEnabled = discoveryCamera!=null
        if (propertySheet.isOpen) propertySheet.hide()
        mapSide.visibility=View.VISIBLE
        map?.style?.let { style ->
            style.getSourceAs<GeoJsonSource>("selection")?.setGeoJson(EMPTY_SELECTION)
            style.getSourceAs<GeoJsonSource>("selection-tap")?.setGeoJson(EMPTY_SELECTION)
            if (hiddenDuplicates.isNotEmpty()) updateDuplicateFilters(style, emptyMap())
        }
    }

    private fun showSelection(
        point: LatLng, geometry: org.maplibre.geojson.Geometry?, parcel: Feature? = null,
        land: List<PublicLandHit>, selectedLand: PublicLandHit? = null, parcelInterior: Boolean = true
    ) {
        val currentMap = map ?: return
        currentMap.style?.let { style ->
            val boundary = geometry?.let { FeatureCollection.fromFeature(Feature.fromGeometry(it)) }
            style.getSourceAs<GeoJsonSource>("selection")?.setGeoJson(boundary ?: EMPTY_SELECTION)
            style.getSourceAs<GeoJsonSource>("selection-tap")?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(point.longitude, point.latitude)))
            updateDuplicateFilters(style, parcel?.let(ParcelDuplicates::renderExclusions).orEmpty())
        }
        val otherBoundaries = land.filter { it !== selectedLand }
        val choose: (() -> Unit)? = if (publicLandVisible && otherBoundaries.isNotEmpty()) ({
            if (otherBoundaries.size == 1) {
                selectPublicBoundary(point, land, otherBoundaries.single())
            } else {
                AlertDialog.Builder(this).setTitle("Public-land boundaries")
                    .setItems(otherBoundaries.map { it.label }.toTypedArray()) { _, index ->
                        selectPublicBoundary(point, land, otherBoundaries[index])
                    }.show()
            }
        }) else null
        val grid=Snow.current
        val depth=when(val mm=grid?.mm(point.latitude,point.longitude) ?: -9999) {
            -9999 -> if(grid==null) "Unavailable · refresh in Layers" else "No data here"
            0 -> "No snow (0 in)"
            in 1..2 -> "Trace (<0.1 in)"
            else -> "%.1f in".format(mm/25.4)
        }
        val place="%.4f, %.4f".format(point.latitude,point.longitude)
        mapSide.visibility=View.GONE
        propertySheet.show(PropertyDetails(parcel, land, selectedLand, RecreationEvidence.nearby(point), RecreationEvidence.destination(point), parcelInterior), choose, place, depth, grid?.status(),parcelVisible,publicLandVisible)
        selectionBack.isEnabled = true

        // Keep a tap near the bottom of the screen above the expanded sheet.
        val projection = currentMap.projection
        val tapped = projection.toScreenLocation(point)
        val visibleHeight = mapView.height - propertySheet.expandedHeight
        if (tapped.y > visibleHeight - 36.dp && visibleHeight > 0) {
            val shift = tapped.y - visibleHeight / 2f
            val center = projection.fromScreenLocation(PointF(mapView.width / 2f, mapView.height / 2f + shift))
            currentMap.moveCamera(CameraUpdateFactory.newLatLng(center))
        }
    }

    private fun selectPublicBoundary(point: LatLng, land: List<PublicLandHit>, hit: PublicLandHit) {
        val installed = region
        val generation = ++parcelGeneration
        parcelWork.execute {
            try {
                val geometry = ParcelDatabase.geometry(hit.pack, hit.key)
                runOnUiThread {
                    if (!destroyed && generation == parcelGeneration && region === installed) {
                        showSelection(point, geometry, land = land, selectedLand = hit)
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (!destroyed && generation == parcelGeneration) {
                        Toast.makeText(this, "Unable to open the selected boundary", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun showLegend() = panel("Map legend") { list,_ ->
        fun row(title:String, sample:View) {
            list.addView(LinearLayout(this).apply {
                gravity=Gravity.CENTER_VERTICAL
                minimumHeight=38.dp
                addView(sample,LinearLayout.LayoutParams(48.dp,26.dp).apply { marginEnd=12.dp })
                addView(TextView(context).apply {
                    text=title
                    textSize=15f
                    setTextColor(panelInk)
                    setPadding(0,4.dp,0,4.dp)
                },LinearLayout.LayoutParams(0,-2,1f))
            })
        }
        fun note(value:String) = list.addView(TextView(this).apply {
            text=value
            setPadding(0,8.dp,0,4.dp)
        })
        fun line(title:String,color:String,size:Int,edge:String="#FFFDF6") {
            row(title,object:View(this@MainActivity) {
                val pen=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                override fun onDraw(canvas:android.graphics.Canvas) {
                    fun stroke(tint:String,weight:Int) {
                        pen.color=Color.parseColor(tint)
                        pen.strokeWidth=weight.dp.toFloat()
                        canvas.drawLine(0f,height/2f,width.toFloat(),height/2f,pen)
                    }
                    stroke(edge,size+3)
                    stroke(color,size)
                }
            })
        }
        fun swatch(title:String,color:String,fillAlpha:Int=255,round:Boolean=false) {
            row(title,android.widget.ImageView(this).apply {
                setImageDrawable(GradientDrawable().apply {
                    setSize(if(round) 18.dp else 36.dp,18.dp)
                    if(round) shape=GradientDrawable.OVAL
                    val tint=Color.parseColor(color)
                    setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(tint,fillAlpha))
                    setStroke(1.dp,if(round) Color.WHITE else tint)
                })
                scaleType=android.widget.ImageView.ScaleType.CENTER
            })
        }
        fun texture(title:String,id:String,base:String?=null) {
            row(title,object:View(this@MainActivity) {
                val tile=MapTextures.tiles.getValue(id)
                val brush=android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply {
                    shader=android.graphics.BitmapShader(tile,android.graphics.Shader.TileMode.REPEAT,android.graphics.Shader.TileMode.REPEAT).apply {
                        val scale=resources.displayMetrics.density/2f
                        setLocalMatrix(android.graphics.Matrix().apply { setScale(scale,scale) })
                    }
                }
                override fun onDraw(canvas:android.graphics.Canvas) {
                    if(base!=null) canvas.drawColor(Color.parseColor(base))
                    val h=if(base==null) 6.dp else height
                    canvas.translate(0f,(height-h)/2f)
                    canvas.drawRect(0f,0f,width.toFloat(),h.toFloat(),brush)
                }
            })
        }
        list.heading("Roads and trails")
        line("Highway","#E5AA28",8)
        line("Paved or unspecified road","#777777",5)
        line("Unpaved road or motor route","#98632E",5)
        line("Forest or logging track","#67452C",4)
        texture("Hiking trail or outdoor footpath","hike")
        texture("Shared recreational path","multi")
        texture("Unclassified path · zoom in","dots")
        texture("Restricted route","closed")
        note("Wider roads indicate higher road classes. Mapped routes and facilities do not establish public access.")
        list.heading("Outdoor destinations")
        val symbols=discoveryIcons()
        fun symbol(title:String,id:String) = row(title,android.widget.ImageView(this).apply {
            setImageBitmap(symbols.getValue(id))
        })
        symbol("Trailhead or trail","walk")
        symbol("Hand carry or nonmotor launch","paddle")
        symbol("Boat ramp or boating access","boat")
        symbol("Waterfall, lake or stream","water")
        symbol("Summit, rock, pass or viewpoint","peak")
        symbol("Park, forest or day use","tree")
        symbol("Camping","tent")
        symbol("Community or other place","town")
        note("Some landmarks and water access sites show only a name. Check site details for launch type and restrictions.")
        swatch("Search destination","#c73350",round=true)
        swatch("GPS position","#298cff",round=true)
        list.heading("Ownership and coverage")
        line("Assessor parcel boundary","#99956C39",2,"#00000000")
        line("Selected parcel",SELECTION_COLOR,5,"#514700")
        swatch("Reported public surface ownership",publicLandColor("surface-ownership"),41)
        swatch("Public agency management",publicLandColor("management"),41)
        swatch("Public agency owned or managed",publicLandColor("owned-or-managed"),41)
        swatch("Administrative boundary",publicLandColor("administrative"),0)
        swatch("County with parcel coverage",OregonOverview.COVERED_COLOR)
        swatch("County without parcel coverage",OregonOverview.UNINSTALLED_COLOR)
        note("Parcel boundaries are approximate. Check property details for ownership and access.")
        list.heading("Land and water")
        texture("Woodland","trees","#659B59")
        texture("Wetland","reeds","#9ACB88")
        swatch("Park","#83D69A")
        swatch("Farmland","#D9B477")
        swatch("Grassland or scrub","#C6D76B")
        swatch("Beach or sand","#EDD19C")
        swatch("Residential · where mapped","#C8C8C8")
        swatch("Industrial · where mapped","#C3ACD2")
        swatch("Water","#69B5DB")
        line("Stream","#69B5DB",2,"#00000000")
        list.heading("Modeled snow depth")
        snowScale(list)
        note("Both zero and missing data are transparent. Tap the map with snow enabled to distinguish No snow (0 in) from No data. Opacity changes the visible tint.")
    }


    private fun sheet(title: String, body: String) {
        val dialog = BottomSheetDialog(this)
        val content = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(24.dp,20.dp,24.dp,32.dp) }
        content.addView(TextView(this).apply { text=title; textSize=23f; setPadding(0,0,0,16.dp) })
        content.addView(TextView(this).apply { text=body; textSize=16f; setTextIsSelectable(true) })
        content.addView(Button(this).apply { text="Close"; setOnClickListener { dialog.dismiss() } })
        dialog.setContentView(ScrollView(this).apply { addView(content) })
        dialog.show()
    }
    private fun showInfo() {
        val installed=region ?: return
        val records=installed.packages.joinToString("\n\n") { p ->
            val m=p.manifest
            "${if(p.enabled) "Enabled" else "Disabled"}: ${m.getString("name")}\n${p.kind} · revision ${m.optInt("revision",1)} · ${"%.2f".format(p.payloadBytes/1048576.0)} MiB\nBounds W,S,E,N: ${m.getJSONArray("bbox")}\nExtracted: ${m.optString("extracted_at")}\n${m.getString("attribution")}"
        }
        sheet("Installed map data", "App v${packageManager.getPackageInfo(packageName,0).versionName}\n\n${countySummary(installed.packages)}\n\n$records\n\n${installed.manifest.getInt("parcel_count")} installed parcel records (overlap resolved on selection).\n\n© OpenStreetMap contributors. Open data under ODbL 1.0: https://www.openstreetmap.org/copyright · https://opendatacommons.org/licenses/odbl/1-0/\nOffline discovery: USGS GNIS and OpenStreetMap contributors (ODbL). Points are representative, not entrances or access permission. Recreation symbols use Oregon State Parks visitor listings, ODFW Easy Angling guides and explicit mapped access tags. Check posted restrictions.\nBoating sites: Oregon State Marine Board, filtered and reclassified by launch and restriction fields. Status can change. Trails: USDA Forest Service TrailNFS and OpenStreetMap.\nOutdoor data: bulk OpenStreetMap, compiled with Tilemaker. The bulk provider is listed per package. Fonts: Noto Sans (SIL OFL 1.1). MapLibre Native (BSD-2-Clause).\n\nSee Layers → Map legend for roads, trails and restrictions. These tags are not proof of access. Confirm restrictions and current closures locally.\n\nCounty public boundary source (owner names withheld): https://services1.arcgis.com/sYGZnQPdJ0azuLyn/arcgis/rest/services/Parcels_OpenDataView/FeatureServer/0\nOriginal owner-enabled regional source: https://services3.arcgis.com/SXXjryU22GsO8OEC/arcgis/rest/services/Parcels/FeatureServer/0\nApproximate assessor-derived boundaries, not surveys. Owner records are displayed from installed sources; download time does not establish ownership freshness. Designated recreation areas use agency records for general access. Posted restrictions and closures take precedence.\n\nStatewide highways and waterways use bulk OpenStreetMap data. Ocean polygons are derived from the OSM coastline using processed water polygons. County boundaries are from Oregon Water Resources Department. All map data, labels and fonts are local. Internet used for manual snow refresh. Vector geometry is stored through zoom 15 and magnified above it. Aerial detail depends on the installed package. Home coverage must be checked privately using GPS.")
    }
    private lateinit var mapSide:LinearLayout
    private val panelInk get()=if((resources.configuration.uiMode and 48)==32) Color.WHITE else pine
    private val pine=Color.rgb(22,59,44)
    private var coverageText=""
    private var searchTerm=""
    private fun control(title:String,icon:Int=0,action:()->Unit)=androidx.appcompat.widget.AppCompatButton(this,null,androidx.appcompat.R.attr.borderlessButtonStyle).apply {
        text=title
        letterSpacing=0f
        textSize=15f
        isAllCaps=false
        setTextColor(pine)
        setPadding(12.dp,0,12.dp,0)
        minHeight=48.dp
        minWidth=48.dp
        gravity=Gravity.CENTER_VERTICAL or Gravity.START
        if(icon!=0) {
            val art=getDrawable(icon)!!.mutate()
            art.setTint(pine)
            art.setBounds(0,0,21.dp,21.dp)
            setCompoundDrawablesRelative(art,null,null,null)
            compoundDrawablePadding=8.dp
        }
        setOnClickListener { action() }
    }
    private fun surface(vertical:Boolean=false)=LinearLayout(this).apply {
        orientation=if(vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        background=GradientDrawable().apply { setColor(Color.rgb(255,254,248));cornerRadius=14.dp.toFloat() }
        elevation=4.dp.toFloat()
        gravity=Gravity.CENTER_VERTICAL
    }
    private fun mapControls(frame:CoordinatorLayout,root:LinearLayout) {
        val top=surface()
        top.addView(control("Search",android.R.drawable.ic_menu_search) { findPlace() }.apply {
            textSize=16f
            contentDescription="Search Oregon"
        },LinearLayout.LayoutParams(0,-2,1f))
        layersButton=control("Layers",R.drawable.ic_layers) { showBasemaps() }
        top.addView(layersButton)
        frame.addView(top,CoordinatorLayout.LayoutParams(-1,-2).apply {
            gravity=Gravity.TOP
            setMargins(10.dp,8.dp,10.dp,0)
        })
        val side=surface(true)
        mapSide=side
        val gps=control("GPS",android.R.drawable.ic_menu_mylocation) { requestGps() }
        side.addView(gps)
        side.addView(control("Fit Oregon"){ fitOregon() })
        frame.addView(side,CoordinatorLayout.LayoutParams(-2,-2).apply {
            gravity=Gravity.BOTTOM or Gravity.END
            setMargins(0,0,10.dp,10.dp)
        })
        locationStatus=TextView(this).apply { text="GPS off · Tap GPS to enable" }
        locationStatus.addTextChangedListener(object:android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) {}
            override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) {}
            override fun afterTextChanged(s:android.text.Editable?) {
                gps.text=if(s.toString().startsWith("GPS ±")) s.toString().substringBefore(" ·") else "GPS"
                gps.contentDescription="GPS · $s"
            }
        })
        val bottom=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
        status=TextView(this).apply {
            text="Loading map…";textSize=13f;setTextColor(Color.WHITE)
            minHeight=48.dp;gravity=Gravity.CENTER_VERTICAL
            setPadding(12.dp,4.dp,4.dp,4.dp)
            setOnClickListener { coverage() }
        }
        bottom.addView(status,LinearLayout.LayoutParams(0,-2,1f))
        bottom.addView(control("Offline maps"){ showRegions() }.apply { setTextColor(Color.WHITE) })
        root.addView(bottom)
        root.addView(TextView(this).apply {
            text="© OpenStreetMap contributors · ODbL"
            setTextColor(Color.rgb(210,231,217));textSize=12f;setPadding(12.dp,0,0,5.dp)
        })
    }

    private fun panel(title:String,build:(LinearLayout,BottomSheetDialog)->Unit) {
        val dialog=BottomSheetDialog(this)
        val list=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(18.dp,10.dp,18.dp,24.dp) }
        val header=LinearLayout(this).apply { gravity=Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply {
            setTextColor(panelInk);text=title;textSize=21f;setTypeface(typeface,android.graphics.Typeface.BOLD)
            ViewCompat.setAccessibilityHeading(this,true)
        },LinearLayout.LayoutParams(0,-2,1f))
        header.addView(control("Done"){ dialog.dismiss() }.apply {setTextColor(panelInk)})
        list.addView(header)
        build(list,dialog)
        dialog.setContentView(ScrollView(this).apply { addView(list) })
        dialog.show()
        dialog.behavior.state=com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
    }
    private fun LinearLayout.heading(value:String) {
        addView(TextView(context).apply {
            setTextColor(panelInk);text=value;textSize=17f;setTypeface(typeface,android.graphics.Typeface.BOLD)
            setPadding(0,14.dp,0,6.dp)
            ViewCompat.setAccessibilityHeading(this,true)
        })
    }
    private fun LinearLayout.entry(name:String,action:()->Unit) {
        addView(control(name,action=action).apply {
            setTextColor(panelInk)
            setPadding(0,4.dp,0,4.dp)
        },LinearLayout.LayoutParams(-1,-2))
    }
    private fun coverage() {
        panel("Map coverage") { list,dialog ->
            list.heading("Map center")
            val p=map?.cameraPosition?.target
            list.addView(TextView(this).apply { text=coverageText+"\n"+(p?.let { "%.4f, %.4f".format(it.latitude,it.longitude) } ?: "") })
            list.heading("Your location")
            list.addView(TextView(this).apply { text=locationStatus.text.toString()+(fix?.let { "\n%.4f, %.4f".format(it.latitude,it.longitude) } ?: "") })
            list.entry("County coverage"){ dialog.dismiss();showCountyCoverage() }
            list.entry("Map legend"){ dialog.dismiss();showLegend() }
            list.entry("Sources and app information"){ dialog.dismiss();showInfo() }
        }
    }
    private fun showBasemaps() {
        panel("Layers") { list,dialog ->
            list.entry("Map legend"){ dialog.dismiss();showLegend() }
            list.heading("Basemap")
            val group=RadioGroup(this).apply { orientation=RadioGroup.HORIZONTAL }
            for(name in listOf("Outdoor","Aerial")) group.addView(RadioButton(this).apply {
                text=name;minHeight=48.dp;id=View.generateViewId()
                isChecked=aerialVisible==(name=="Aerial")
                setOnClickListener { chooseBasemap(name=="Aerial") }
            },RadioGroup.LayoutParams(0,-2,1f))
            list.addView(group)
            list.heading("Ownership")
            list.addView(CheckBox(this).apply {
                text="Parcel boundaries";isChecked=parcelVisible;minHeight=48.dp
                setOnClickListener { toggleParcels() }
            })
            list.addView(CheckBox(this).apply {
                text="Public land";isChecked=publicLandVisible;minHeight=48.dp
                setOnCheckedChangeListener { _,on ->
                    publicLandVisible=on
                    parcelGeneration++
                    for(name in region?.publicLandLayerIds.orEmpty()) map?.style?.getLayer(name)?.setProperties(
                        visibility(if(on) Property.VISIBLE else Property.NONE))
                }
            })
            list.heading("Snow")
            list.addView(TextView(this).apply { text="Tap any map location for depth and land records." })
            snowOptions(list)
        }
    }
    private fun chooseBasemap(aerial: Boolean) {
        aerialVisible = aerial
        basemapPreferences.edit().putBoolean("aerial", aerial).apply()
        applyBasemap()
        updateStatus()
    }

    private fun applyBasemap() {
        val style = map?.style ?: return
        for (id in region?.aerialLayerIds.orEmpty()) {
            style.getLayer(id)?.setProperties(visibility(if (aerialVisible) Property.VISIBLE else Property.NONE))
        }
    }

    private fun showRegions() {
        panel("Offline maps") { list,dialog ->
            val packs=region?.packages.orEmpty()
            list.addView(TextView(this).apply { text="${packs.count { it.enabled }} enabled of ${packs.size} · "+android.text.format.Formatter.formatFileSize(context,packs.sumOf { it.payloadBytes }) })
            list.entry("Installed packages"){ dialog.dismiss();managePackages() }
            list.entry("Map coverage"){ dialog.dismiss();coverage() }
            list.entry("Import county ZIP or .olepack"){ if(!importing) { dialog.dismiss();importer.launch(arrayOf("*/*")) } }
            list.entry("Enable all county maps"){ dialog.dismiss();reloadPackages { region?.store?.enableCountyMaps() } }
            list.entry("Sources and app information"){ dialog.dismiss();showInfo() }
            list.heading("Map shortcuts")
            list.entry("Return to downloaded basemap"){ dialog.dismiss();home() }
            list.entry("Saved destinations"){
                dialog.dismiss()
                val places=listOf("Gervais countryside","St. Louis Ponds","Willamette Mission State Park","Silver Falls State Park","Salem","Gates","Detroit")
                val coords=listOf(45.108 to -122.897,45.114 to -122.932,45.085 to -123.045,44.89 to -122.63,44.942 to -123.035,44.755 to -122.416,44.735 to -122.151)
                AlertDialog.Builder(this).setTitle("Destination shortcuts").setItems(places.toTypedArray()){ _,i ->
                    go(coords[i].first,coords[i].second,listOf(13.0,15.0,14.0,13.0,15.0,16.0,15.0)[i])
                }.show()
            }
        }
    }
    private fun showCountyCoverage() {
        val installed=region ?: return
        val catalog=runCatching { assets.open("county-catalog.json").bufferedReader().use { JSONObject(it.readText()) } }.getOrNull()
        if(catalog==null) { sheet("County coverage","County catalog is unavailable in this build. Installed packages remain listed under Manage installed packages.");return }
        val entries=catalog.getJSONArray("packages")
        val lines=(0 until entries.length()).map { i ->
            val entry=entries.getJSONObject(i);val pack=installed.packages.firstOrNull { it.id==entry.getString("id") }
            val state=when { pack==null -> "Missing";!pack.enabled -> "Installed, disabled";else -> "Installed, enabled" }
            "$state: ${entry.getString("name")}\n${entry.getInt("parcel_count")} records · ${entry.getJSONArray("partition_bbox")}"
        }
        val base=installed.packages.firstOrNull { it.id=="marion-outdoors" }
        val owners=installed.packages.filter { it.kind=="owners" }.joinToString("\n") { "${if(it.enabled) "Enabled" else "Disabled"}: ${it.manifest.getString("name")} · ${it.manifest.getInt("owner_count")} matched records · ${OwnerDatabase.dateDescription(it.manifest)}" }.ifEmpty { "Private county ownership dataset not installed" }
        sheet("County coverage","${countySummary(installed.packages)}\n\nCounty basemap: ${if(base==null) "Missing" else if(base.enabled) "Installed, enabled" else "Installed, disabled"}\n\nOwnership information:\n$owners\n\n${lines.joinToString("\n\n")}\n\nOwnership needs the county parcel regions as well as an owner file. Missing data does not mean land has no owner. Import the complete county ZIP to install all required maps at once. Existing regions and enable/disable settings are retained; Offline maps > Enable all county maps activates the installed county coverage.\n\nOptional: original Gervais OSIP 2024 aerial. Individual .olepack downloads remain supported.")
    }
    private fun additionalCountySummary(packs: List<MapPackage>): String =
        packs.filter { it.kind=="parcels" && it.manifest.optString("county")!="41047" && it.manifest.has("county") }
            .groupBy { it.manifest.getString("county") }.entries.sortedBy { it.key }.joinToString("\n\n") { (fips, regions) ->
                val title = OregonCounty.name(fips) ?: fips
                val details = regions.joinToString("\n") { pack ->
                    val m = pack.manifest
                    val total = m.getInt("parcel_count")
                    val owners = m.optInt("owner_count")
                    val status = if(pack.enabled) "Installed, enabled" else "Installed, disabled"
                    "$status · $total parcels · $owners owner names · ${total-owners} unavailable\n" +
                        "${m.getString("parcel_source")}\nRetrieved ${m.getString("extracted_at")}"
                }
                "$title County · $fips\n$details"
            }

    private fun countySummary(packs: List<MapPackage>): String {
        val parcels=packs.filter { it.manifest.optString("source_namespace")=="marion-open" && it.kind=="parcels" }
        val owners=packs.filter { it.kind=="owners" && it.enabled }
        val base=packs.any { it.id=="marion-outdoors" && it.enabled }
        val count=owners.filter { it.manifest.optString("county") == "41047" }.maxOfOrNull { it.manifest.getInt("owner_count") } ?: 0
        val marion = "County parcel regions: ${parcels.size}/16 installed · ${parcels.count { it.enabled }}/16 enabled\nCounty basemap: ${if(base) "ready" else "missing or disabled"}\nOwner records enabled: $count\n"+
            if(parcels.count { it.enabled }==16 && base && count==115870) "County offline ownership coverage ready" else "County coverage incomplete. Owner names require the matching parcel regions; an owner file alone cannot supply their boundaries."
        return listOf(marion,additionalCountySummary(packs)).filter { it.isNotBlank() }.joinToString("\n\n")
    }
    private fun go(lat: Double,lon: Double,zoom: Double) { startupUntil=0; map?.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat,lon),zoom)) }
    private fun managePackages() {
        val installed=region ?: return
        val packs=installed.packages
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Installed packages")
            .setItems(packs.map { "${if(it.enabled) "✓" else "○"} ${it.manifest.getString("name")} · ${android.text.format.Formatter.formatFileSize(this,it.payloadBytes)}" }.toTypedArray()) { _, index ->
                val pack=packs[index];val actions=mutableListOf(if(pack.enabled) "Disable" else "Enable", "Show coverage")
                if(pack.id in installed.previousPackageIds) actions.add("Restore previous version")
                if(pack.id !in setOf("willamette-silver-outdoors","gervais-original-parcels")) actions.add("Delete downloaded package")
                androidx.appcompat.app.AlertDialog.Builder(this).setTitle(pack.manifest.getString("name"))
                    .setItems(actions.toTypedArray()) { _, action ->
                        when(actions[action]) {
                            "Disable", "Enable" -> {
                                if(pack.enabled && pack.kind=="vector" && packs.count { it.enabled && it.kind=="vector" }==1) {
                                    Toast.makeText(this,"Keep at least one vector basemap enabled",Toast.LENGTH_LONG).show()
                                } else reloadPackages { installed.store.setEnabled(pack.id,!pack.enabled) }
                            }
                            "Show coverage" -> { val b=pack.manifest.getJSONArray("bbox");go((b.getDouble(1)+b.getDouble(3))/2,(b.getDouble(0)+b.getDouble(2))/2,13.0) }
                            "Restore previous version" -> reloadPackages { installed.store.rollback(pack.id) }
                            "Delete downloaded package" -> androidx.appcompat.app.AlertDialog.Builder(this)
                                .setTitle("Delete downloaded package?").setMessage("Delete ${pack.manifest.getString("name")} and its retained versions from this app? You can import it again later.")
                                .setNegativeButton("Cancel",null).setPositiveButton("Delete") { _, _ -> reloadPackages { installed.store.remove(pack.id) } }.show()
                        }
                    }.show()
            }.show()
    }
    private fun reloadPackages(action: () -> Unit = {}) {
        if(importing) return
        importing=true
        Thread {
            try {
                action()
                val updated=Region(this)
                runOnUiThread { if(!destroyed) { importing=false;loadMap(updated,false) } }
            } catch(e: Exception) {
                runOnUiThread { importing=false;sheet("Package operation failed", "${e.message}\nThe previous map remains available.") }
            }
        }.start()
    }
    private fun importDocuments(uris: List<Uri>) {
        reloadPackages {
            val store=region?.store ?: PackageStore(this)
            var completed=0;var packageCount=0;var ruleUpdates=0;val failures=mutableListOf<String>()
            for(uri in uris) {
                try {
                    val fileName = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                        null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                    contentResolver.openInputStream(uri)?.use { input ->
                        if (fileName?.endsWith(".olerules", ignoreCase = true) == true) {
                            OwnershipRules.install(this, input)
                            ruleUpdates++
                        } else {
                            packageCount += store.importDownload(input) { message -> runOnUiThread { if (!destroyed) status.text = message } }
                        }
                    } ?: error("Cannot open selected document")
                    completed++
                } catch(e: SecurityException) { failures.add("Android denied file access. Download the ZIP fully and choose it again from Files > Downloads.") }
                catch(e: Exception) { failures.add("${uri.lastPathSegment}: ${e.message}") }
            }
            val summary=countySummary(store.installed())
            val hasOwners=store.installed().any { it.kind=="owners" }
            runOnUiThread { if(!destroyed) {
                if(uris.size>1 || packageCount>1 || failures.isNotEmpty() || hasOwners) sheet("Import results","$completed of ${uris.size} files imported · $packageCount map packages installed.\n$summary\n${failures.joinToString("\n")}\nA failed complete county ZIP leaves the previous installation intact. Offline maps > Enable all county maps activates installed regions.")
                else Toast.makeText(this, if (ruleUpdates > 0) "Ownership rules updated" else "Package validated and installed", Toast.LENGTH_LONG).show()
            } }
        }
    }
    private fun fitOregon() {
        startupUntil=0
        val currentMap = map?.takeIf { ready } ?: return
        clearSelection()
        currentMap.animateCamera(CameraUpdateFactory.newLatLngBounds(OregonOverview.bounds, 0.0, 0.0, 24.dp))
    }

    fun home() {
        startupUntil=0
        val b=region?.manifest?.getJSONArray("bbox") ?: return
        map?.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng((b.getDouble(1)+b.getDouble(3))/2,(b.getDouble(0)+b.getDouble(2))/2),11.0))
    }
    private fun toggleParcels() {
        parcelVisible = !parcelVisible
        parcelGeneration++
        for (name in region?.parcelLayerIds ?: emptyList()) map?.style?.getLayer(name)?.setProperties(visibility(if(parcelVisible) Property.VISIBLE else Property.NONE))
        loadLegacyViewport()
        Toast.makeText(this, if(parcelVisible) "Parcels visible" else "Parcels hidden", Toast.LENGTH_SHORT).show()
    }
    private var fallbackVisible=false
    private fun updateStatus() {
        if (!::status.isInitialized || !ready) return
        val online = connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val target=map?.cameraPosition?.target
        val bounds=map?.projection?.visibleRegion?.latLngBounds
        val installed=region ?: return
        val county=target?.let { installed.centerCounty(it.latitude,it.longitude) }
        val zoom=map?.cameraPosition?.zoom ?: 0.0
        val overview = target != null && OregonOverview.contains(target.latitude, target.longitude) &&
            (map?.cameraPosition?.zoom ?: 0.0) < OregonOverview.REGIONAL_ZOOM
        val detail=if(!overview && target!=null && !installed.containsParcel(target.latitude,target.longitude)) " · parcels not installed here" else ""
        val minimumAerialZoom = if (aerialVisible && target != null) {
            installed.aerialStartsAtZoom(target.latitude, target.longitude)
        } else null
        val aerial = when {
            !aerialVisible -> ""
            minimumAerialZoom == null -> " · No aerial coverage at map center"
            (map?.cameraPosition?.zoom ?: 0.0) < minimumAerialZoom -> " · Zoom in for aerial imagery"
            else -> " · Aerial enabled"
        }
        val fallback=target!=null && !installed.contains(target.latitude,target.longitude)
        if(fallback!=fallbackVisible) {
            fallbackVisible=fallback
            for(id in listOf("water","rivers","highways")) map?.style?.getLayer("fallback-oregon-$id")
                ?.setProperties(visibility(if(fallback) Property.VISIBLE else Property.NONE))
        }
        val area=if(county==null || zoom<7) "" else "$county County · "
        coverageText = (if(online) "Online · " else "Offline · ") + area + when {
            overview -> "Oregon overview"
            target==null || bounds==null -> "Map loading"
            else -> installed.outdoorStatus(target,bounds,zoom)
        } + detail + aerial + parcelLoadNote + (LocalTiles.lastError?.let { " · tile read failed: $it" } ?: "")
        val scope=when {
            LocalTiles.lastError!=null -> "Tile error"
            overview || fallback -> "Overview"
            detail.isNotEmpty() -> "No parcels"
            else -> "Local map"
        }
        status.text=(if(online) "" else "Offline · ")+(county?.takeIf { zoom>=7 } ?: "Oregon")+" · "+scope+"  ›"
        status.contentDescription="Map coverage · $coverageText"
    }
    internal lateinit var labels:DiscoveryLabels
    private val labelWork=parcelWorker()
    private val searchWork=parcelWorker()
    private var labelRevision=0
    private var startupUntil=0L
    private fun initialCamera() {
        val cached=runCatching {
            if(locations.isProviderEnabled(LocationManager.GPS_PROVIDER))
                locations.getLastKnownLocation(LocationManager.GPS_PROVIDER) else null
        }.getOrNull()
        startupUntil=SystemClock.elapsedRealtime()+10000
        val best=listOfNotNull(fix,cached).filter(::usableGps).maxByOrNull { it.elapsedRealtimeNanos }
        if(best!=null) {
            fix=best
            centerInitial(best)
        } else map?.moveCamera(CameraUpdateFactory.newLatLngBounds(OregonOverview.bounds,0.0,0.0,24.dp))
    }
    private fun usableGps(l:Location)=l.provider==LocationManager.GPS_PROVIDER && l.hasAccuracy() &&
        l.accuracy in 0f..100f && SystemClock.elapsedRealtimeNanos()-l.elapsedRealtimeNanos in 0L..120_000_000_000L
    private fun centerInitial(l:Location) {
        startupUntil=0
        go(l.latitude,l.longitude,if(region?.contains(l.latitude,l.longitude)==true) 11.0 else 8.5)
    }

    private fun refreshLabels() {
        val m=map ?: return
        val installed=region ?: return
        if(!ready || destroyed) return
        val bounds=m.projection.visibleRegion.latLngBounds
        val zoom=m.cameraPosition.zoom.toInt().coerceIn(5,16)
        val generation=++labelRevision
        labelWork.execute {
            val features=installed.discovery.visible(bounds,zoom)
            runOnUiThread {
                if(!destroyed && ready && generation==labelRevision && installed===region)
                    labels.rows=features
            }
        }
    }

    private var onNearbyFix:(()->Unit)?=null
    private fun findPlace() {
        val installed=region ?: return
        startupUntil=0
        val query=EditText(this).apply { hint="Town, park, trail or landmark"; isSingleLine=true;minHeight=48.dp;imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH }
        val results=ListView(this).apply { minimumHeight=96.dp }
        val help=TextView(this).apply {
            text="Offline · Locations do not establish public access."
            setPadding(8.dp,4.dp,8.dp,6.dp)
        }
        val body=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(14.dp,0,14.dp,0)
            addView(query)
            addView(help)
            addView(results,LinearLayout.LayoutParams(-1,0,1f))
        }
        val dialog=android.app.Dialog(this,android.R.style.Theme_Material_Light_NoActionBar)
        val done=control("Back to map"){ dialog.dismiss() }
        body.addView(done,0)
        body.setBackgroundColor(Color.WHITE)
        query.setTextColor(pine)
        query.setHintTextColor(Color.DKGRAY)
        help.setTextColor(Color.DKGRAY)
        query.setOnEditorActionListener { v,_,_ ->
            androidx.core.view.WindowInsetsControllerCompat(dialog.window!!,v).hide(WindowInsetsCompat.Type.ime())
            true
        }
        dialog.setContentView(body)
        ViewCompat.setOnApplyWindowInsetsListener(body) { v,insets ->
            val bars=insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(14.dp,bars.top,14.dp,bars.bottom)
            insets
        }
        var revision=0
        query.addTextChangedListener(object:android.text.TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) {}
            override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int) {}
            override fun afterTextChanged(s:android.text.Editable?) {
                val term=s.toString().trim()
                val id=++revision
                searchTerm=term
                if(term.length<2) {
                    results.adapter=null
                    help.text="Enter at least two characters · offline search"
                    return
                }
                help.text="Searching Oregon…"
                results.isEnabled=false
                query.postDelayed({
                    if(!dialog.isShowing || id!=revision) return@postDelayed
                    searchWork.execute {
                        val hits=installed.discovery.search(term)
                        runOnUiThread {
                            if(!dialog.isShowing || id!=revision || destroyed) return@runOnUiThread
                            help.text=if(hits.isEmpty()) "No matches · try a shorter name" else "Offline · Check access before visiting."
                            results.isEnabled=true
                            results.adapter=object:ArrayAdapter<String>(dialog.context,android.R.layout.simple_list_item_1,hits.map { r ->
                                val distance=fix?.takeIf(::usableGps)?.let {
                                    val meters=FloatArray(1)
                                    Location.distanceBetween(it.latitude,it.longitude,r.y,r.x,meters)
                                    " · %.1f mi".format(meters[0]/1609.344)
                                }.orEmpty()
                                "${r.name}\n${r.kind} · ${r.county} County$distance"+if(installed.contains(r.y,r.x)) "" else " · Overview only"
                            }) {
                                override fun getView(position:Int,convertView:View?,parent:android.view.ViewGroup):View {
                                    val row=super.getView(position,convertView,parent) as TextView
                                    row.layoutParams=AbsListView.LayoutParams(-1,-2)
                                    row.setSingleLine(false)
                                    val label=row.text.toString()
                                    row.text=android.text.SpannableString(label).apply {
                                        val split=label.indexOf('\n')
                                        if(split>0) {
                                            setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD),0,split,33)
                                            setSpan(android.text.style.RelativeSizeSpan(.88f),split,length,33)
                                        }
                                    }
                                    row.setTextColor(pine)
                                    row.textSize=16f
                                    row.setPadding(6.dp,12.dp,6.dp,12.dp)
                                    return row
                                }
                            }
                            results.setOnItemClickListener { _,_,pos,_ ->
                                val spot=hits[pos]
                                discoveryCamera=null
                                discoveryGps=null
                                dialog.dismiss()
                                clearSelection()
                                val local=installed.contains(spot.y,spot.x)
                                map?.style?.getSourceAs<GeoJsonSource>("destination")?.setGeoJson(spot.feature())
                                labels.selected=spot
                                go(spot.y,spot.x,if(!local && !spot.boating && !spot.prominent && spot.kind!="Trail") 8.6 else when(spot.kind) {
                                    "Community","Forest" -> 11.0
                                    "Park & reserve","Lake & pond" -> 13.0
                                    else -> 15.0
                                })
                                Toast.makeText(this@MainActivity,spot.name+if(local) "" else " · Overview only, no detailed map installed",Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                },180)
            }
        })
        val modes=LinearLayout(this)
        val places=control("Find Places") {}
        val nearby=control("Nearby Discovery") {}
        fun LinearLayout.even(v:View,weight:Float=1f) {
            addView(v,LinearLayout.LayoutParams(0,-2,weight))
        }
        modes.even(places)
        modes.even(nearby,1.45f)
        body.addView(modes,1)
        val filters=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; visibility=View.GONE }
        body.addView(filters,2)
        val locationRow=LinearLayout(this)
        val origin=control("Map center ▾") {}
        val range=control("10 mi ▾") {}
        val options=control("Filters ▾") {}
        locationRow.even(origin,1.4f)
        locationRow.even(range)
        locationRow.even(options)
        filters.addView(locationRow)
        val choices=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; visibility=View.GONE }
        filters.addView(choices)
        fun option(title:String,enabled:Boolean)=CheckBox(this).apply {
            text=title; isChecked=enabled; minHeight=48.dp; setTextColor(pine)
            choices.addView(this)
        }
        val mapped=option("Mapped destinations",true)
        val inferred=option("Inferred exploration areas",true)
        val documented=option("Documented access only",false)
        val generation=java.util.concurrent.atomic.AtomicInteger()
        var gps=false
        var radius=10
        var waiting=false
        fun refresh() {
            val ticket=generation.incrementAndGet()
            results.adapter=null
            results.isEnabled=false
            val center=if(gps) fix?.takeIf(::usableGps)?.let { LatLng(it.latitude,it.longitude) }
                else map?.cameraPosition?.target
            waiting=gps && center==null
            if(center==null) {
                help.text=if(gps) "No recent precise GPS fix. Enable GPS or select Map center." else "Map center unavailable"
                return
            }
            val m=mapped.isChecked
            val i=inferred.isChecked
            val d=documented.isChecked
            if(!m && !i) { help.text="Choose at least one category in Filters."; return }
            val miles=radius
            help.text="Checking offline maps…"
            searchWork.execute {
                val hits=runCatching {
                    Nearby.search(applicationContext,installed,center,miles,m,i,d) { ticket!=generation.get() }
                }
                runOnUiThread {
                    if(ticket!=generation.get() || destroyed || !dialog.isShowing) return@runOnUiThread
                    val rows=hits.getOrNull()
                    help.text=when {
                        rows==null -> "Offline lookup failed. Check installed map data."
                        rows.isEmpty() -> "No matching sites. Try a wider radius or change Filters."
                        else -> (if(d) "Documented only · " else "")+"Scores out of 100 · Verify access. Points aren’t entrances."
                    }
                    if(rows.isNullOrEmpty()) return@runOnUiThread
                    results.isEnabled=true
                    results.adapter=object:ArrayAdapter<String>(dialog.context,android.R.layout.simple_list_item_1,rows.map { it.label(center) }) {
                        override fun getView(position:Int,convertView:View?,parent:android.view.ViewGroup):View {
                            val row=super.getView(position,convertView,parent) as TextView
                            row.layoutParams=AbsListView.LayoutParams(-1,-2)
                            row.setSingleLine(false)
                            row.setPadding(6.dp,12.dp,6.dp,12.dp)
                            row.setTextColor(pine)
                            row.textSize=14f
                            row.text=android.text.SpannableString(row.text).apply {
                                val end=indexOf('\n')
                                setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD),0,end,33)
                                setSpan(android.text.style.RelativeSizeSpan(1.18f),0,end,33)
                            }
                            return row
                        }
                    }
                    results.setOnItemClickListener { _,_,pos,_ ->
                        val entry=rows[pos]
                        val site=entry.site
                        discoveryCamera=map?.cameraPosition
                        discoveryGps=fix?.takeIf(::usableGps)?.let { Location(it) }
                        val p=site.point
                        dialog.dismiss()
                        clearSelection()
                        val spot=Spot(site.name,if(site.mapped) "Trail" else "Forest","",p.longitude,p.latitude,8,"","")
                        labels.selected=spot
                        map?.style?.getSourceAs<GeoJsonSource>("destination")?.setGeoJson(spot.feature())
                        go(p.latitude,p.longitude,if(installed.contains(p.latitude,p.longitude)) 14.0 else 12.0)
                        Toast.makeText(this@MainActivity,entry.access+" · Representative point"+if(installed.contains(p.latitude,p.longitude)) "" else " · Overview only",Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        listOf(mapped,inferred,documented).forEach { it.setOnCheckedChangeListener { _,_->refresh() } }
        options.setOnClickListener {
            choices.visibility=if(choices.visibility==View.GONE) View.VISIBLE else View.GONE
            options.text=if(choices.visibility==View.GONE) "Filters ▾" else "Filters ▴"
        }
        fun menu(button:View,labels:List<String>,select:(Int)->Unit) {
            PopupMenu(this,button).apply {
                labels.forEachIndexed { index,label -> menu.add(0,index,0,label) }
                setOnMenuItemClickListener { select(it.itemId); true }
                show()
            }
        }
        range.setOnClickListener {
            val radii=listOf(2,5,10,25,50)
            menu(range,radii.map { "$it mi" }) { radius=radii[it];range.text="$radius mi ▾";refresh() }
        }
        origin.setOnClickListener {
            menu(origin,listOf("Map center","GPS")) {
                gps=it==1
                origin.text=if(gps) "GPS ▾" else "Map center ▾"
                refresh()
                if(waiting) requestGps()
            }
        }
        fun activate(useNearby:Boolean) {
            for(button in listOf(places,nearby)) {
                val active=(button===nearby)==useNearby
                button.isSelected=active
                button.gravity=Gravity.CENTER
                button.backgroundTintList=null
                button.background=GradientDrawable().apply {
                    setColor(if(active) Color.rgb(220,239,228) else Color.WHITE)
                    cornerRadius=8.dp.toFloat()
                }
                button.setTypeface(android.graphics.Typeface.DEFAULT,if(active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                button.setTextColor(pine)
            }
            query.visibility=if(useNearby) View.GONE else View.VISIBLE
            filters.visibility=if(useNearby) View.VISIBLE else View.GONE
        }
        activate(false)
        nearby.setOnClickListener {
            revision++
            dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            val keyboard=getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            keyboard.hideSoftInputFromWindow(query.windowToken,0)
            query.clearFocus()
            nearby.isFocusableInTouchMode=true
            nearby.requestFocus()
            dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            activate(true)
            body.postDelayed({
                if(dialog.isShowing && nearby.isSelected) keyboard.hideSoftInputFromWindow(body.windowToken,0)
            },250)
            refresh()
        }
        places.setOnClickListener {
            waiting=false
            generation.incrementAndGet()
            dialog.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            activate(false)
            results.adapter=null
            query.setText(searchTerm)
            query.setSelection(query.length())
            query.requestFocus()
            androidx.core.view.WindowInsetsControllerCompat(dialog.window!!,query).show(WindowInsetsCompat.Type.ime())
        }
        onNearbyFix={ if(waiting && gps && nearby.isSelected) refresh() }
        dialog.setOnDismissListener { generation.incrementAndGet();onNearbyFix=null }
        dialog.show()
        query.setText(searchTerm)
        query.setSelection(query.length())
        query.requestFocus()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    private fun requestGps() {
        startupUntil=0
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION),1)
        } else {
            recenterOnFix=true
            startGps()
            fix?.let { if ((android.os.SystemClock.elapsedRealtimeNanos()-it.elapsedRealtimeNanos)/1e9 < 30) recenter(it) }
        }
    }
    private fun startGps() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        try {
            val precise=checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
            val provider=if(precise) LocationManager.GPS_PROVIDER else LocationManager.NETWORK_PROVIDER
            if (!locations.isProviderEnabled(provider)) { locationStatus.text="Location provider off · enable Android Location"; return }
            locations.requestLocationUpdates(provider,2000L,2f,this,Looper.getMainLooper())
            locationStatus.text=if(precise) "Waiting for GPS fix…" else "Approximate location only · precise GPS recommended offline"
        } catch(error: Exception) { locationStatus.text="GPS unavailable: ${error.message}" }
    }
    private fun recenter(location: Location) {
        val currentMap = map?.takeIf { ready && rendererResumed } ?: return
        recenterOnFix=false
        currentMap.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(location.latitude,location.longitude),17.0))
    }

    private fun renderLocation(location: Location) {
        if (!ready || !rendererResumed) return
        map?.style?.getSourceAs<GeoJsonSource>("gps")?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(location.longitude,location.latitude)))
        labels.gps=LatLng(location.latitude,location.longitude)
        locationStatus.text="GPS ±${location.accuracy.toInt()} m" + if(region?.contains(location.latitude,location.longitude)==true) "" else " · location outside detailed map coverage"
        if(usableGps(location)) onNearbyFix?.invoke()
        if(recenterOnFix) recenter(location)
    }

    override fun onLocationChanged(location: Location) {
        if (destroyed || !rendererResumed || location.latitude !in -90.0..90.0 ||
            location.longitude !in -180.0..180.0) return
        if(ready && SystemClock.elapsedRealtime()<startupUntil && usableGps(location)) centerInitial(location)
        if(discoveryCamera!=null && usableGps(location) &&
            location.elapsedRealtimeNanos > (discoveryGps?.elapsedRealtimeNanos ?: -1L)) {
            discoveryGps=Location(location)
        }
        fix=location
        renderLocation(location)
        gpsFixCount++
        val now = SystemClock.elapsedRealtime()
        if (now >= nextGpsSummary) {
            logMap("GPS updates=$gpsFixCount")
            nextGpsSummary = now + 60_000L
        }
    }
    override fun onProviderDisabled(provider: String) { locationStatus.text="Location provider disabled" }
    override fun onProviderEnabled(provider: String) { locationStatus.text="Waiting for GPS fix…" }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==1 && grantResults.any { it==PackageManager.PERMISSION_GRANTED }) { recenterOnFix=true; startGps() }
        else locationStatus.text="Location permission denied · map still works offline"
    }
    override fun onStart() { super.onStart(); mapView.onStart(); connectivity.registerDefaultNetworkCallback(networkCallback); networkRegistered=true }
    override fun onResume() {
        super.onResume()
        rendererResumed = true
        resumedAt = SystemClock.elapsedRealtime()
        mapView.onResume()
        // Ask the restored surface to present the current style even when the camera is idle.
        mapView.post { if (rendererResumed && ready && !destroyed) map?.triggerRepaint() }
        expectFrame()
        logMap("resume")
        startGps()
        fix?.let { renderLocation(it) }
    }

    override fun onPause() {
        rendererResumed = false
        mapView.removeCallbacks(checkRender)
        locations.removeUpdates(this)
        logMap("pause")
        mapView.onPause()
        super.onPause()
    }

    override fun onStop() { if(networkRegistered) { connectivity.unregisterNetworkCallback(networkCallback); networkRegistered=false }; mapView.onStop(); super.onStop() }

    override fun onDestroy() {
        labels.map=null
        destroyed=true
        mapView.removeCallbacks(checkRender)
        parcelGeneration++
        viewportGeneration++
        parcelWork.shutdownNow()
        legacyWork.shutdownNow()
        labelWork.shutdownNow()
        searchWork.shutdownNow()
        mapView.onDestroy()
        region = null
        map = null
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // UI_HIDDEN is a lifecycle notification. Actual pressure can trim the directory cache.
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            trimMapMemory("trim level=$level")
        }
    }

    private fun trimMapMemory(event: String) {
        LocalTiles.trim()
        if (rendererResumed && ready && lastFrameAt >= resumedAt && !destroyed) mapView.onLowMemory()
        logMap(event)
    }

    private fun expectFrame() {
        if (!rendererResumed || destroyed) return
        expectedFrameAfter = SystemClock.elapsedRealtime()
        mapView.removeCallbacks(checkRender)
        mapView.postDelayed(checkRender, 8_000L)
    }

    private fun logMap(event: String, warning: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        val summary = "$event ready=$ready resumed=$rendererResumed aerial=$aerialVisible " +
            "frameAgeMs=${if (lastFrameAt == 0L) -1 else now - lastFrameAt} " +
            "completeFrameAgeMs=${if (lastCompleteFrameAt == 0L) -1 else now - lastCompleteFrameAt} " +
            LocalTiles.diagnostics()
        if (warning) Log.w("OLEMap", summary) else Log.i("OLEMap", summary)
    }

    companion object {
        private val EMPTY_SELECTION = FeatureCollection.fromFeatures(emptyList<Feature>())
        // Native prefetch is a zoom delta, not a geographic ring. Zero avoids an
        // extra lower-zoom tile pyramid on low-memory phones. Tune only with evidence.
        const val PARCEL_PREFETCH_ZOOM_DELTA=0
        private const val LEGACY_PARCEL_ZOOM = 14f
        const val LEGACY_PREFETCH_MARGIN=0.10
    }
    override fun onLowMemory() { super.onLowMemory(); trimMapMemory("low memory") }
    override fun onSaveInstanceState(outState: Bundle) { outState.putString("lastQuery",searchTerm);super.onSaveInstanceState(outState); mapView.onSaveInstanceState(outState) }
    private val Int.dp get() = (this*resources.displayMetrics.density).toInt()
}

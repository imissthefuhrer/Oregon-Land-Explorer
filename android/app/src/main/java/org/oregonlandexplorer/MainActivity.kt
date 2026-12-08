Warning: truncated output (original token count: 11179)
Total output lines: 671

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
    lateinit var mapView: MapView
    var map: MapLibreMap? = null
    var region: Region? = null
    @Volatile var ready = false
    private lateinit var status: TextView
    private lateinit var locationStatus: TextView
    private lateinit var propertySheet: PropertySheet
    private lateinit var selectionBack: OnBackPressedCallback
    private var parcelVisible = true
    private var publicLandVisible = true
    private var aerialVisible = false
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
    private var tilePolicyApplied=false
    private var rendererResumed=false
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
        root.addView(TextView(this).apply {
            text = "Oregon Land Explorer"; textSize = 22f; setTextColor(Color.WHITE); setPadding(16,12,16,8)
        })
        status = TextView(this).apply { text = "Checking installed map…"; setTextColor(Color.WHITE); setPadding(16,4,16,8); textSize = 14f }
        root.addView(status)
        mapView = MapView(this)
        mapView.onCreate(savedInstanceState)
        val mapFrame = CoordinatorLayout(this)
        mapFrame.addView(mapView, CoordinatorLayout.LayoutParams(-1, -1))
        mapFrame.addView(Button(this).apply {
            text = "Legend"
            isAllCaps = false
            minHeight = 48.dp
            setOnClickListener { showLegend() }
        }, CoordinatorLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.TOP or Gravity.END
            setMargins(8.dp, 4.dp, 8.dp, 0)
        })
        mapFrame.addView(Button(this).apply {
            text = "Fit Oregon"
            isAllCaps = false
            minHeight = 48.dp
            setOnClickListener { fitOregon() }
        }, CoordinatorLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.TOP or Gravity.START
            setMargins(8.dp, 4.dp, 8.dp, 0)
        })
        selectionBack = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() { clearSelection() }
        }
        onBackPressedDispatcher.addCallback(this, selectionBack)
        propertySheet = PropertySheet(this, mapFrame, ::clearSelection)
        root.addView(mapFrame, LinearLayout.LayoutParams(-1,0,1f))
        locationStatus = TextView(this).apply { text = "GPS off · Tap GPS to enable"; setTextColor(Color.WHITE); setPadding(16,8,16,4) }
        root.addView(TextView(this).apply { text="© OpenStreetMap contributors · ODbL · Sources: Info"; textSize=11f; setTextColor(Color.WHITE); setPadding(12,3,12,0); setOnClickListener { showInfo() } })
        root.addView(locationStatus)
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun button(label: String, action: () -> Unit) {
            controls.addView(Button(this).apply { text=label; textSize=12f; setOnClickListener { action() } }, LinearLayout.LayoutParams(0,56.dp,1f))
        }
        button("GPS") { requestGps() }
        button("Region") { showRegions() }
        button("Parcels") { toggleParcels() }
        button("Info") { showInfo() }
        root.addView(controls)
        setContentView(root)
        val activity=java.lang.ref.WeakReference(this)
        LocalTiles.onError={ message -> activity.get()?.let { a -> a.runOnUiThread { if(!a.destroyed) a.status.text="Local tile read failed: $message" } } }
        mapView.getMapAsync { loaded ->
            map = loaded
            loaded.uiSettings.isLogoEnabled = false
            loaded.uiSettings.isAttributionEnabled = false // Full source attribution lives in the Info sheet.
            loaded.setMaxZoomPreference(19.0)
            // Map-ready can precede native renderer creation during recreation.
            // Renderer-dependent cache policy belongs after its first complete frame.
            loaded.addOnCameraMoveStartedListener { reason ->
                // Camera moves initiated by the app (including sheet placement)
                // must not discard an exact tap queued for the current map.
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) parcelGeneration++
                viewportGeneration++
            }
            loaded.addOnCameraIdleListener { updateStatus();loadLegacyViewport() }
            mapView.addOnDidFinishRenderingMapListener { fully ->
                if(fully && rendererResumed && !destroyed) {
                    if(!tilePolicyApplied) {
                        tilePolicyApplied=true
                        loaded.setPrefetchZoomDelta(PARCEL_PREFETCH_ZOOM_DELTA)
                        loaded.setTileCacheEnabled(false)
                    }
                    if(mapReadyMs==0L) mapReadyMs=android.os.SystemClock.elapsedRealtime()-launchedAt
                }
            }
            loaded.addOnMapClickListener { point -> selectParcel(point) }
            Thread {
                try {
                    val installed = Region(this)
                    runOnUiThread { if(!destroyed) { region = installed; loadMap(installed) } }
                } catch (error: Exception) {
                    runOnUiThread { status.text = "Map installation failed: ${error.message}" }
                }
            }.start()
        }
    }

    private fun loadMap(installed: Region, resetCamera: Boolean = true) {
        ready=false
        LocalTiles.lastError=null
        clearSelection()
        viewportGeneration++
        val camera=map?.cameraPosition
        map?.setStyle(Style.Builder().fromJson(installed.style(aerialVisible))) { style ->
            style.addSource(GeoJsonSource("parcels", FeatureCollection.fromFeatures(arrayOf<Feature>())))
            style.addLayer(FillLayer("parcel-fill", "parcels").apply {
                minZoom = LEGACY_PARCEL_ZOOM
                setProperties(fillColor("#ffb547"), fillOpacity(0.025f))
            })
            style.addLayer(LineLayer("parcel-line", "parcels").apply {
                minZoom = LEGACY_PARCEL_ZOOM
                setProperties(lineColor("#b27a25"), lineWidth(1.1f))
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
            style.addSource(GeoJsonSource("gps", FeatureCollection.fromFeatures(arrayOf<Feature>())))
            style.addLayer(CircleLayer("gps-dot", "gps").withProperties(circleColor("#298cff"),circleRadius(8f),circleStrokeColor("#ffffff"),circleStrokeWidth(3f)))
            for(name in installed.parcelLayerIds) style.getLayer(name)?.setProperties(visibility(if(parcelVisible) Property.VISIBLE else Property.NONE))
            for(name in installed.publicLandLayerIds) style.getLayer(name)?.setProperties(
                visibility(if(publicLandVisible) Property.VISIBLE else Property.NONE))
            fix?.let { onLocationChanged(it) }
            LocalTiles.retain(installed.localTileKeys)
            ready = true
            if(resetCamera) home() else camera?.let { map?.moveCamera(CameraUpdateFactory.newCameraPosition(it)) }
            updateStatus();loadLegacyViewport()
        }
    }

    fun selectParcel(point: LatLng): Boolean {
        val installed = region ?: return false
        if(!ready) return false
        val inspectLand = publicLandVisible && installed.publicLandPackages.any…5179 tokens truncated…lat: Double,lon: Double,zoom: Double) { map?.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat,lon),zoom)) }
    private fun managePackages() {
        val installed=region ?: return
        val packs=installed.packages
        androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Installed packages")
            .setItems(packs.map { "${if(it.enabled) "✓" else "○"} ${it.manifest.getString("name")}" }.toTypedArray()) { _, index ->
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
                runOnUiThread { if(!destroyed) { region=updated;importing=false;loadMap(updated,false) } }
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
                if(uris.size>1 || packageCount>1 || failures.isNotEmpty() || hasOwners) sheet("Import results","$completed of ${uris.size} files imported · $packageCount map packages installed.\n$summary\n${failures.joinToString("\n")}\nA failed complete county ZIP leaves the previous installation intact. Region > Enable all county maps activates installed regions.")
                else Toast.makeText(this, if (ruleUpdates > 0) "Ownership rules updated" else "Package validated and installed", Toast.LENGTH_LONG).show()
            } }
        }
    }
    private fun fitOregon() {
        val currentMap = map?.takeIf { ready } ?: return
        clearSelection()
        currentMap.animateCamera(CameraUpdateFactory.newLatLngBounds(OregonOverview.bounds, 0.0, 0.0, 24.dp))
    }

    fun home() {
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
    private fun updateStatus() {
        if (!::status.isInitialized || !ready) return
        val online = connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val target=map?.cameraPosition?.target
        val bounds=map?.projection?.visibleRegion?.latLngBounds
        val installed=region ?: return
        val regionLabel=installed.manifest.getString("name")
        val fullyInside = bounds != null && installed.contains(bounds.latitudeNorth,bounds.longitudeEast) && installed.contains(bounds.latitudeSouth,bounds.longitudeWest)
        val overview = target != null && OregonOverview.contains(target.latitude, target.longitude) &&
            (map?.cameraPosition?.zoom ?: 0.0) < OregonOverview.REGIONAL_ZOOM
        val detail=if(!overview && target!=null && !installed.containsParcel(target.latitude,target.longitude)) " · parcels not installed here" else ""
        val aerial=if(aerialVisible && target!=null && !installed.containsAerial(target.latitude,target.longitude)) " · aerial not installed here" else ""
        status.text = (if(online) "Online · " else "Offline · ") + when {
            overview -> "Oregon overview"
            target == null || !installed.contains(target.latitude,target.longitude) -> "Detailed map not installed here"
            !fullyInside -> "Local $regionLabel · view extends beyond download"
            else -> "Local $regionLabel · ready"
        } + detail + aerial + parcelLoadNote + (LocalTiles.lastError?.let { " · tile read failed: $it" } ?: "")
    }
    private fun requestGps() {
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
        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(location.latitude,location.longitude),17.0))
        recenterOnFix=false
    }
    override fun onLocationChanged(location: Location) {
        fix=location
        map?.style?.getSourceAs<GeoJsonSource>("gps")?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(location.longitude,location.latitude)))
        locationStatus.text="GPS ±${location.accuracy.toInt()} m" + if(region?.contains(location.latitude,location.longitude)==true) "" else " · location outside detailed map coverage"
        if(recenterOnFix) recenter(location)
    }
    override fun onProviderDisabled(provider: String) { locationStatus.text="Location provider disabled" }
    override fun onProviderEnabled(provider: String) { locationStatus.text="Waiting for GPS fix…" }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode==1 && grantResults.any { it==PackageManager.PERMISSION_GRANTED }) { recenterOnFix=true; startGps() }
        else locationStatus.text="Location permission denied · map still works offline"
    }
    override fun onStart() { super.onStart(); mapView.onStart(); connectivity.registerDefaultNetworkCallback(networkCallback); networkRegistered=true }
    override fun onResume() { super.onResume();tilePolicyApplied=false;rendererResumed=true;mapView.onResume(); startGps() }
    override fun onPause() { rendererResumed=false;locations.removeUpdates(this); mapView.onPause(); super.onPause() }
    override fun onStop() { if(networkRegistered) { connectivity.unregisterNetworkCallback(networkCallback); networkRegistered=false }; mapView.onStop(); super.onStop() }
    override fun onDestroy() { destroyed=true;parcelGeneration++;viewportGeneration++;parcelWork.shutdownNow();legacyWork.shutdownNow();mapView.onDestroy();super.onDestroy() }
    override fun onTrimMemory(level: Int) { super.onTrimMemory(level);if(level>=android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) { if(rendererResumed && tilePolicyApplied && !destroyed) mapView.onLowMemory();LocalTiles.trim() } }
    companion object {
        private val EMPTY_SELECTION = FeatureCollection.fromFeatures(emptyList<Feature>())
        // Native prefetch is a zoom delta, not a geographic ring. Zero avoids an
        // extra lower-zoom tile pyramid on low-memory phones. Tune only with evidence.
        const val PARCEL_PREFETCH_ZOOM_DELTA=0
        private const val LEGACY_PARCEL_ZOOM = 14f
        const val LEGACY_PREFETCH_MARGIN=0.10
    }
    override fun onLowMemory() { super.onLowMemory(); if(rendererResumed && tilePolicyApplied && !destroyed) mapView.onLowMemory();LocalTiles.trim() }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); mapView.onSaveInstanceState(outState) }
    private val Int.dp get() = (this*resources.displayMetrics.density).toInt()
}

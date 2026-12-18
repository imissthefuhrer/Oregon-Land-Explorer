# Marion County offline aerial

Import the separate `marion-aerial.olepack` from **Region → Import .olepack from Downloads**. On the map, tap **Layers** and choose **Outdoor** or **Aerial**. The app remembers the choice. The status line reports missing imagery at the map center, and the outdoor map fills uncovered areas. The package can be disabled, deleted, or updated under **Region → Manage installed packages**. A newer revision of the same package ID replaces the active version and preserves the previous version for rollback.

## Source verification

Marion County's [2025 ArcGIS item](https://oregon-geo.maps.arcgis.com/home/item.html?id=8679448fd391415d809afe6fbbb0c139#overview) is an ArcGIS Online pointer to EagleView's public WMTS, with no license field. The April–May 2025 capture is 2-inch GSD in urban areas and along I-5 and Hwy 22, and 6-inch GSD in rural areas. [WMTS capabilities](https://svc.pictometry.com/Image/22A82E1A-145B-9293-7FFE-E586574E7BC2/wmts?SERVICE=WMTS&REQUEST=GetCapabilities) identify the 2025 layer as `PICT-ORMARI25-Kh2FiWiBeT`. It advertises PNG via REST and KVP GetTile. Its single matrix set is GoogleMapsCompatible, EPSG:3857, with 256×256 tiles. KVP samples returned PNG at zoom 20 in rural Marion, zoom 21 near Detroit, and zoom 22 in Salem. The layer limits cover zooms 8–22. The advertised WGS84 envelope is [-123.241533727, 44.643985075, -121.895484663, 45.320957652]. The county boundary extends farther east to -121.733119643. The service envelope is rectangular and gives the outer limits of published tiles.

The public WMTS advertises GetCapabilities and GetTile. Native deliverables documented in the [Marion County EagleView contract](https://www.co.marion.or.us/BOC/Documents/2015BoardCalendars/01___AssOff_Pictometry_Aerial%20Imagery_AO-6458-25.pdf) include offline orthomosaic tiles delivered to the customer by download or drive, in formats including GeoTIFF, JPEG2000 and MrSID. The contract also documents hosted WMS/WMTS. Public redistribution rights and a public bulk download for the 2025 imagery could not be verified.

The package uses [OSIP 2024](https://geohub.oregon.gov/datasets/47780b7a5b454554855f68e97c44b5bf/about), the statewide June–August 2024 collection at 1-foot native ground resolution. Oregon publishes it via GEOHub and describes GEOHub downloads as free to use in its [data FAQ](https://www.oregon.gov/eis/geo/Pages/faq.aspx). The [official OSIP ImageServer](https://imagery.oregonexplorer.info/arcgis/rest/services/OSIP_2024/OSIP_2024_WM/ImageServer) has tile package export disabled. Its image export supports EPSG:3857 output, JPEG, and up to 15,000×4,100 pixels. The existing Gervais exporter uses this operation. The county builder requests aligned blocks and clips the resulting tiles to the [published Marion County boundary](https://github.com/imissthefuhrer/Oregon-Land-Explorer/releases/download/marion-county-v0.4.0/county-boundary.json), generalized by 12 m in Web Mercator. WebP preserves alpha at the boundary. Each aerial package adds its own raster layer below the parcel and public-land layers.

## Countywide size estimates

Approximate ground pixel sizes are at latitude 45°. These estimates include the lower zoom pyramid and use 18–23 KB per 256-pixel tile, rounded from OSIP WebP quality 85 samples. Actual bytes depend on scenery and the county mask. Higher EagleView levels are rough county-equivalent projections, since only some areas have 2-inch capture and the WMTS footprint is smaller.

| Maximum XYZ zoom | Ground pixel | Estimated package |
| --- | --- | --- |
| 16 | 1.69 m | 0.39–0.50 GB |
| 17 | 0.85 m | 1.58–2.02 GB |
| 18 | 0.42 m | 6.3–8.1 GB |
| 19 | 0.21 m | 25–32 GB |
| 20 | 0.106 m | 101–129 GB |
| 21 | 0.053 m | 404–516 GB |

Zoom 17 targets buildings, forest roads, clearings and waterways. Narrow trails can require the Outdoor trail layer or finer imagery, especially under tree canopy. Zoom 17 is the highest stored level for the initial countywide package. The camera zooms through level 24, using the last stored imagery level while retaining exact parcel lookup and selection geometry. This app accepts independent raster PMTiles packages through stored zoom 22, the renderer's supported tile source range. Overlapping packages render by stored zoom so more detailed imagery appears above the standard county layer. At matching stored zoom, capture date breaks ties. Missing detail falls back to the next installed raster layer, then Outdoor. Each regional package has its own ID, so updates replace only that region. The county aerial package contains one WebP PMTiles archive and a checksummed manifest.

## Rebuild and validate

```sh
python -m pipeline.marion_aerial county-boundary.json output/imagery --cache output/imagery-cache
python -m pipeline.verify_marion_aerial output/imagery/marion-aerial.olepack output/imagery/validation.json
```

The signed release workflow verifies the application ID, exact previous signing certificate, offline assets, and absence of Android internet permission. It installs v0.10.2 first and upgrades with `adb install -r`. The offline instrumentation test uses two overlapping Marion OSIP packages built with the same raster pipeline and checks parcel selection beyond the standard package’s stored zoom.

# Outdoor map 0.15.0

The Android package adds a statewide route layer independent of the installed county list. The 22,702,482 byte PMTiles v3 archive contains 18,373 gzip MVT tiles at z10–14. LocalTiles overzooms it. It is copied once to app storage, alongside the versioned 12,488,704 byte discovery index. The previous index can remain on upgrades. Future data changes require new filenames and an APK update. No county reimport is necessary. Detailed roads, land cover, cadastral lines and public land still depend on local packages. The statewide overview does not replace them.

## What changed

The former Tilemaker rules emitted path, footway, steps, cycleway, bridleway and track from z12. The county style grouped the first five. Named POI extraction skipped peaks and rocks. GNIS/OSM search already included the Clackamas summits Table Rock (44.9702, −122.3101), Rooster Rock (44.9540, −122.3266) and Chicken Rock (44.9556, −122.3287). The old SQL and Canvas thresholds held these until z12, pillars until z15. Text could then lose collisions to other names. The new index starts summits and pillars by z10, prioritizes outdoor icons and keeps homonyms across counties. Rooster Rock in the Columbia Gorge is a separate Multnomah pillar. New nodes add 28 rocks, 21 caves, 33 passes/saddles, 15 cliffs and one arch. The 3,881 summits, 393 waterfalls and 921 trailheads already had search entries. Representative points may differ from entrances. Existing recreation hints stay keyed to original row IDs. The reservoir rules still apply.

Routes are rendered once from the statewide archive instead of drawing the former county trail layer as well. This avoids double painting but older package-only paths absent from the current feed may disappear. Track roads remain in regional road layers. Cream casings sit above snow and public land. Magenta #E00089 cores use a z16 width of 2.9 for foot routes, 4.3 for shared routes and 2.7 for agency additions. Shared paths have a 1.4 white center stripe. The uncertain class uses a narrow light pink center inside a 3.2 berry outline. Native dash arrays and separate symbol marks failed to render in the Android 15 emulator. Sidewalks and pedestrian streets wait until z16. Purple marks restrictions, muted brown motor traffic. Pink indicates physical classification or documented use, never assurance of legal access or current maintenance. Conditional tags, seasonal status and route relations are not fully resolved.

| Input class | Named | Unnamed | Approx km |
|---|---:|---:|---:|
| OSM foot routes | 5,013 | 52,411 | 9,874 |
| Shared | 4,476 | 4,889 | 3,701 |
| Uncertain | 3,500 | 14,053 | 9,261 |
| Sidewalk/crossing/pedestrian street | 2,431 | 88,528 | 6,079 |
| Restricted | 901 | 6,302 | 1,273 |
| Motor | 168 | 95 | 530 |
| Additional USFS fragments | 2,432 | 0 | 1,544 |

These are ways and clipped segments. Length uses approximate Oregon metres per degree. All 36 county polygons intersect routes. The old bundled detailed corridor had no statewide pedestrian geometry. In the same z14 tile at Silver Falls it had 50 non-track path features versus 50 new fragments including 29 uncertain and one restricted. Mission had 24 versus 24, now split into 8 shared and 16 uncertain. The Table Rock tile went from no detailed paths to three foot and two uncertain fragments. Counts depend on clipping, generalization and segmentation.

In boxes ±0.025° longitude and ±0.018° latitude around the following centers, combined input counts and unnamed subsets were Table Rock 8/4, Silver Falls 109/66, Agnes Creek (44.959, −124.016) 472/463 including 218 urban street features, Grand Island (45.127, −123.038) 0/0, Mission 40/32, Cochran Pond 2/2 both uncertain, Hood 63/33, Wallowa (45.27, −117.21) 48/30 and Bend 2,266/2,233. Zero means no qualifying line in that box. No undocumented connectors were drawn.

## Boating

The Oregon State Marine Board [public layer](https://www.arcgis.com/home/item.html?id=63176689a50541b8863b530b29f9ea36) had 1,824 rows, 1,236 marked for public display. Classification, field reduction and spatial matching are project changes without agency endorsement. Of 259 previously indexed generic records, 219 within 150 m of a selected agency site were replaced, retaining names as aliases. That heuristic may combine neighboring facilities. There are now 308 hand-carry or nonmotor sites (Bandon paddle launch), 523 trailered ramps (Molalla River State Park), eight ramp plus hand carry (Riverview Park), 20 other facilities, three docks of unknown launch suitability (Port of Garibaldi Guest Dock), 299 records flagged for restrictions, updates or private operation and 40 residual generic records. These are 1,201 search records, not a count of open launches. Nine lack county values. Trailered does not establish motor permission. Teal paddles precede blue ramps in label placement. Offline status dates from extraction. Check current restrictions locally.

## Data and rebuild

Start from the tagged v0.14.0 discovery.sqlite and priorities.tsv. Use Python 3.12 with osmium 4.4.0, shapely 2.2.0, numpy 2.6.0, pyogrio 0.13.0 and pmtiles 3.8.2. Run from the worktree root with a fresh ignored output directory. Use only locally generated pickle intermediates.

1. Extract assets/overview/counties.geojson from v0.14.0 to output/counties.json. Download [Geofabrik Oregon](https://download.geofabrik.de/north-america/us/oregon.html) as output/or.pbf. Snapshot replication 2026-12-28 21:21 UTC. © OpenStreetMap contributors, [ODbL 1.0](https://www.openstreetmap.org/copyright). The derived routes and discovery databases are available in this repository under ODbL 1.0.
2. Extract [USDA Forest Service TrailNFS](https://data.fs.usda.gov/geodata/edw/edw_resources/shp/S_USA.TrailNFS_Publish.zip) into output/fs. Archive files dated May 2025. Federal public GIS provided without warranty. Run pipeline/outdoor_paths.py then pipeline/outdoor_tiles.py. Use nonmotor TERRA lines with pedestrian use and no reported hiker restriction field. Screen against OSM including tracks using segment midpoints within 35 m, retaining runs of at least 100 m. Of about 6,422 candidate km, 4,878 km were suppressed by proximity and fragment length. Parallel trails may be lost, displaced duplicates may remain. No completeness claim.
3. Query https://services.arcgis.com/uUvqNMGPm7axC2dD/arcgis/rest/services/Boating_Access_Sites_OA/FeatureServer/0/query?where=1%3D1&outFields=*&outSR=4326&f=geojson into output/boats.json, then append &resultOffset=1000 for output/more.json. Check pagination again on refresh. Run pipeline/outdoor_index.py once and pipeline/outdoor_nodes.py once. Run python -m unittest tests.test_outdoor_routes.
4. [BLM OR/WA](https://gis.blm.gov/orarcgis/rest/services/Facility/BLM_OR_GTRN_PUB_Trails/MapServer) returned 29 lines in the Table Rock test envelope. Seven indicated trails on roads and 22 had uncertain road status. They were not imported. Regional [Metro RLIS](https://rlisdiscovery.oregonmetro.gov/) and state or local catalogs were not established as statewide, redistribution-ready supplemental feeds. No separate municipal, county or OPRD geometry was merged. Agency-managed sites can still occur in OSM and Marine Board records.

Input SHA-256 digests

```
92c50799485adbc2842671d000dc336b24d253b0a20f208cf3ce68b39c002d44  output/or.pbf
3ef74da7adc6e7febd95562999b8981e1b7001a5ca11ea92764a419c3829ffd1  output/fs.zip
5c455803955425fa1eaba0840f45e2f2749bd539cae6c7c8cda2d19707ad0120  output/boats.json
0eae13f68ae2debd6decdde66a8da811ce93cbeec496f6d5a6684279f2f89f09  output/more.json
```

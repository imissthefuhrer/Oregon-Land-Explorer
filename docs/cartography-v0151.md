# Map and legend 0.15.1

The v0.15.0 overlay assigned the same magenta to shared routes, foot routes and streets (z16+), plus berry and pink to uncertain paths. Its basic walk rule admitted ordinary footways from z11. The shared rule ran before sidewalk checks. Regional trails were already skipped. The supplemental MVT only stored k, so a style filter could not recover land context. Of 185,199 inputs only 20 repeated a normalized line exactly. This check does not measure partial overlaps. Forest Service proximity filtering remains unchanged.

The new pass uses the same [Oregon snapshot and USFS sources](outdoor-v0150.md). From the repository root run python -m pipeline.outdoor_paths, python -m pipeline.route_context and python -m pipeline.outdoor_tiles with the optional GIS environment. For this release the original output/combined.pkl supplied the original ordered routes, including agency fragments. We applied contextualize to that cache, then ran the same MVT and PMTiles writer. Use fresh MBTiles output. No search, county or ownership regeneration is needed.

Routes explicitly marked as pedestrian streets, sidewalks or crossings are hidden. Evidence includes hiking relations, trail tags, natural surfaces, park and woodland polygons, development and proximity to local roads. No city filter is applied. The midpoint approximation can misclassify long ways crossing land uses. Incomplete tagging, missing polygons and paths through developed park facilities can produce errors. Purple indicates uncertainty at z14+. Brown double lines show tracks, which may include farm tracks. Gray includes missing surface information. Charcoal indicates a mapped restriction, not a complete legal access determination. Native dash arrays were unreliable in 0.15.0, so route styles use solid lines and center stripes.

## Geometry audit

Identical ordered names and lines before and after, including 2,432 USFS fragments (1,544 km). Hiking routes intersect all 36 county polygons. Of 58,250 changed classes (10,018 km), 46,293 (2,057.5 km) join the hidden street class. All 137,252 hidden segments remain in the source input to the tile writer. 9,772 formerly uncertain lines gain hiking context. Pink now represents 28,033 OSM lines (21,293 unnamed) and the USFS fragments, about 17,100 km total. Lengths use the original approximate Oregon projection.

In boxes extending 0.012° east/west and 0.009° north/south from the emulator centers, input lines outside the street class changed as follows. The old street class itself also appeared at z16. Counts include restricted and uncertain classes and do not account for zoom thresholds or clipping.

| Center | Previous | New |
|---|---:|---:|
| Salem | 797 | 346 |
| Portland | 771 | 351 |
| Woodburn | 43 | 11 |
| Lincoln City | 188 | 70 |
| Bend | 243 | 75 |
| Beaverton | 433 | 68 |

In the larger 0.15.0 benchmark boxes, Table Rock keeps 8 lines, Silver Falls 109, Mission 40 and Cochran 2. The Grand Island box still has no input lines. Neither proximity to a community nor absence of a name disqualifies the Agnes Creek paths.

Run python -m unittest tests.test_cartography tests.test_outdoor_routes for local checks. Android comparison and upgrade checks run in .github/workflows/cartography-v0151.yml. The offline index retains 1,201 boating records including 308 hand carry/nonmotor records. The versioned overlay takes an additional copy on upgrade. Older overlays are not deleted.

© OpenStreetMap contributors, ODbL 1.0. See the linked source notes for licensing, source dates and coverage limitations.

Deep snow filled the Mount Hood test viewport with pink behind the trail. The highest snow band now uses dark blue. The original millimeter thresholds, transparent zero and absent data, caching and tap inspection remain unchanged.

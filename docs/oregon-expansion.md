# Oregon offline expansion

Clackamas is the first expansion county. The app builds on the Marion v0.6.0
importer. The new ZIP format installs county parcels and the outdoor basemap in
one transaction. Statewide agency layers install separately and are reusable.
Package management supports enable, disable and previous-version restore for
each package. The private v0.6.0 release remains the Marion fallback.

## Installation after hosted acceptance

Install the signed v0.7 APK over v0.6.0 to retain existing settings, maps and
owners. In **Region → Import complete county ZIP**, select **Clackamas-County.zip**.
Use **Import .olepack from Downloads** for the statewide agency files.
**Parcels** controls outlines. **Region → Hide public-land shading** controls
agency overlays. At zoom 14 or closer, a tap shows parcel and agency records
covering the exact point. **Region → County coverage** shows parcel counts,
owner-name availability, and sources. Legal public access remains unknown.

## Source decisions and limits

- Clackamas CMap supplies TLNO, PARCEL_NUMBER and geometry. The parcel number
  remains a separate identifier. The county directs owner-name inquiries to
  Assessment & Taxation. The service catalog showed a data edit on November
  24, 2026. The hosted build checks object IDs, count, source editing metadata,
  county location, geometry validity and duplicates. Object IDs are scoped to
  the source and are unsuitable for cross-source joins. The county provides an
  accuracy disclaimer. Public redistribution terms for this export are
  unconfirmed. [County CMap](https://www.clackamas.us/cmap) · [Parcel service](https://services3.arcgis.com/I2eWXOndpF9m8oKC/ArcGIS/rest/services/Taxlots_CMap/FeatureServer/0)
- BLM reports surface jurisdiction. The package selects PROPERTY_STATUS=BLM
  polygons and labels them as management records. [BLM Oregon/Washington service](https://services1.arcgis.com/KbxwQRRfWyEYLgp4/arcgis/rest/services/BLM_OR_Management_Ownership_Polygon_Hub/FeatureServer/0)
- The USGS PAD-US fee layer contributes a separate surface-ownership package
  for Oregon records classified as federal fee land with BLM in the owner
  field. Multipart records are indexed as bounded polygons with the source
  ID retained. PAD-US is an inventory of protected areas, and the app leaves legal
  public access unknown. [PAD-US 4.1 fee layer](https://edits.nationalmap.gov/arcgis/rest/services/PAD-US/PAD_US_4_1/MapServer/0)
- Oregon Parks and Recreation Department publishes approximate property
  boundaries for land it owns or manages. The package uses that combined
  classification. [OPRD property boundaries](https://maps.prd.state.or.us/arcgis/rest/services/Land_ownership/Oregon_State_Parks/FeatureServer/0)
- The State Land Inventory publishes a surface-owner field. The publisher
  documents gaps and inconsistencies and advises verification with the land
  agency and deed. [Department of State Lands inventory](https://maps.dsl.state.or.us/arcgis/rest/services/SlisPublic/FeatureServer/0)
- The ODF statewide compilation reports manager and fee-title fields separately.
  ODF's Forestland Management Classification System describes stewardship
  emphasis within state forests. Its separate GIS polygons are still unresolved.
  [ODF statewide service](https://services1.arcgis.com/CD5mKowwN6nIaqd8/arcgis/rest/services/library_bnd_or_land_management_2026/FeatureServer/0) · [ODF state forests](https://www.oregon.gov/ODF/Working/Pages/StateForests.aspx)
- USFS Surface Ownership selects the Forest Service owner classification with
  acquired or reserved public-domain status. Forest administrative boundaries
  can encompass inholdings. [USFS Surface Ownership](https://apps.fs.usda.gov/arcx/rest/services/EDW/EDW_ALPStatusAndEncumbrance_01/MapServer/80)
- The Newberg Yamhill layer exposes MapTaxlot and OWNER1–OWNER3. Population,
  currency, matching and private-use terms still need confirmation.
  [Newberg parcel layer](https://portal.newbergoregon.gov/server/rest/services/OpenGOV_Service/MapServer/8) · [County GIS](https://www.yamhillcounty.gov/162/Geographic-Info-Systems)
- Washington County's Urban Services layer describes a join to Orion.
  Full coverage, owner availability and source dates need checking. Metro
  publishes a regional parcel candidate. [Washington source](https://gispub.co.washington.or.us/server/rest/services/Urban_Services_Plan_Framework/Urban_Services_Framework/FeatureServer/151) · [Metro RLIS](https://services2.arcgis.com/McQ0OlIABe29rJJy/arcgis/rest/services/Taxlots_%28Public%29/FeatureServer/3)

## Verification

Configuration lives in regions/oregon-sources.json. Source inventory, source
dates and polygon validation are recorded by the hosted package builder. The
private acceptance workflow compares Marion ownership and geometry before and
after an in-place upgrade, imports the Clackamas bundle and all six statewide
layers, and runs source-derived point tests in airplane mode.

SQLite retains exact lookup polygons. PMTiles supplies the display polygons.
The app uses short-lived SQLite connections, reads large geometry rows in
bounded chunks, and closes each PMTiles range read.
The existing shared PMTiles directory cache is capped at 8 MiB. Emulator PSS
samples require a completed private run.

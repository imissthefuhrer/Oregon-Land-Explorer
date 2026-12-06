# Oregon Land Explorer v0.10.0 county data

Import each county ZIP from **Region → Import complete county ZIP** in the signed v0.9.5 app. The county ZIPs contain their parcel and outdoor basemap packages. The existing Oregon overview and six statewide public-land layers remain in place. The North Willamette outdoor basemap already covers Yamhill and Washington.

## County inventory and ownership sources

| County | Source rows | Usable parcel polygons | Primary owner records | Source notes |
| --- | ---: | ---: | ---: | --- |
| Polk | 36,037 | 36,037 | 34,917 | November 2026 active assessment roll joined using county tax-lot and account identifiers. The October geometry export supplied 4,925 historical owner entries. |
| Yamhill | 51,331 | 51,331 | 49,337 | The county Assessment & Taxation layer publishes primary and additional owner fields. |
| Washington | 201,762 | 201,762 | 201,300 | County Assessment & Taxation parcels and recorded owner field. Four spatial packages preserve full source geometries and identifiers. SQLite compaction preserved every row and fit the archive within the existing app’s staging limit. |
| Linn | 54,642 | 54,642 | 0 | The no-cost county layer publishes parcel polygons. Ownership remains unknown unless the statewide public-land evidence supports a classification. |
| Benton | 37,700 | 37,699 | 9,637 | County GIS parcel geometry and public owner-party layer. The inventory includes one degenerate ring that cannot form a parcel polygon. There are 15,259 additional polygons with multiple reported parties preserved in Technical Details. |

Source inventory and checksums distinguish source row counts from installable polygons and named owners. For Washington, a parcel with no footprint on the maximum-zoom tile grid can be reported as SQLite-only if the source has no interior at that grid scale and independent quantization collapses it. The exact source geometry remains available for selection.

## Ownership validation

Run the county audit with its assessor package and the six installed statewide reference packages. The audit inventories primary, historical, and co-reported owner names, compares assessor title to public-land claims where polygons intersect, and keeps management roles and boundary uncertainty separate. The audit produces an aggregate report for delivery and a private review artifact containing original source names and IDs.

The signed revision 19 ownership configuration recognizes two uniquely attributable truncated labels for the Confederated Tribes of the Grand Ronde Community of Oregon. The reviewed-label generator checks official name prefixes and controlled agency abbreviations against the registry. It emits only variants that identify one public entity. Trust names without a beneficiary, unresolved district labels, and distinct agency claims are retained for source review.

| County | Assessor-to-public-land overlaps | Equivalent conflicts resolved against v0.9.4 | Supported title contradictions | Old warnings requiring more evidence |
| --- | ---: | ---: | ---: | ---: |
| Polk | 3,966 | 209 | 190 | 1,812 |
| Yamhill | 3,536 | 616 | 170 | 1,272 |
| Washington | 3,506 | 559 | 125 | 1,694 |
| Linn | 5,737 | 0 | 0 | 0 |
| Benton | 5,616 | 68 | 155 | 1,666 |
| Total | 22,361 | 1,452 | 640 | 6,444 |

Revision 19 evaluated 381,471 county parcels and 62,533 statewide reference records. The combined inventory contains 306,882 distinct raw names and 12,994 resolved identities. It flags 498 distinct government or tribal labels as unresolved. Unclassified personal or organization names are tracked separately from government identity gaps.

Linn has no published assessor names in its downloadable parcel source. Its zero contradictions therefore reflect missing title evidence. Among Yamhill’s existing v0.9.5 results, the signed update changes eight previously unresolved Grand Ronde comparisons to supported contradictions and keeps twelve boundary-limited comparisons unresolved. Controlled agency abbreviations resolve 55 additional naming conflicts in Polk without changing any supported contradiction there.

[Signed ownership configuration and checksums](https://github.com/imissthefuhrer/Oregon-Land-Explorer-Private-Data/releases/tag/expansion-v0.10.0-ownership-r19)

## Published counties

- [Polk County ZIP and verification evidence](https://github.com/imissthefuhrer/Oregon-Land-Explorer-Private-Data/releases/tag/expansion-v0.10.0-polk)
- [Yamhill County ZIP and verification evidence](https://github.com/imissthefuhrer/Oregon-Land-Explorer-Private-Data/releases/tag/expansion-v0.10.0-yamhill)
- [Washington County ZIP and verification evidence](https://github.com/imissthefuhrer/Oregon-Land-Explorer-Private-Data/releases/tag/expansion-v0.10.0-washington)
- [Linn County ZIP and verification evidence](https://github.com/imissthefuhrer/Oregon-Land-Explorer-Private-Data/releases/tag/expansion-v0.10.0-linn)
- [Benton County ZIP and verification evidence](https://github.com/imissthefuhrer/Oregon-Land-Explorer-Private-Data/releases/tag/expansion-v0.10.0-benton)

## Android acceptance

Each county ZIP passed an independent import and parcel-selection test in airplane mode on the unchanged signed v0.9.5 app. Debug PSS navigation samples were collected after three passes through the parcel checks.

| County | PSS samples in MiB |
| --- | --- |
| Polk | 119.5, 111.0, 111.6 |
| Yamhill | 170.4, 120.5, 121.3 |
| Washington | 173.6, 169.4, 132.5 |
| Linn | 147.5, 130.0, 130.0 |
| Benton | 141.0, 133.1, 129.8 |

The combined Android API 35 test imported all ten published ZIPs in airplane mode and retained the prior package manifests, 115,870 Marion owner records, and all six statewide public-land layers. It installed signed ownership rules revision 19, compared parcel owner names with source-derived expectations, and exercised selection and highlighting across the Polk–Yamhill and Linn–Benton county borders. The three navigation snapshots were 135.3, 142.1, and 138.2 MiB PSS. The Android crash log was empty. The test used a hosted emulator.

[Combined Android acceptance evidence](https://github.com/imissthefuhrer/Oregon-Land-Explorer-Private-Data/actions/runs/47612614142/artifacts/15972273211)

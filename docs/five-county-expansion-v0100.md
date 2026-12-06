# Oregon Land Explorer v0.10.0 county data

Import each county ZIP from **Region → Import complete county ZIP** in the signed v0.9.5 app. The county ZIPs contain their parcel and outdoor basemap packages. The existing Oregon overview and six statewide public-land layers remain in place. The North Willamette outdoor basemap already covers Yamhill and Washington.

## County inventory and ownership sources

| County | Source rows | Usable parcel polygons | Primary owner records | Source notes |
| --- | ---: | ---: | ---: | --- |
| Polk | 36,037 | 36,037 | 34,917 | November 2026 active assessment roll joined using county tax-lot and account identifiers. The October geometry export supplied 4,925 historical owner entries. |
| Yamhill | 51,331 | 51,331 | 49,337 | The county Assessment & Taxation layer publishes primary and additional owner fields. |
| Washington | 201,762 | 201,762 | 201,300 | County Assessment & Taxation parcels and recorded owner field. Spatial partitions preserve full source geometries and identifiers. |
| Linn | 54,642 | 54,642 | 0 | The no-cost county layer publishes parcel polygons. Ownership remains unknown unless the statewide public-land evidence supports a classification. |
| Benton | 37,700 | 37,699 | 9,637 | County GIS parcel geometry and public owner-party layer. The inventory includes one degenerate ring that cannot form a parcel polygon. There are 15,259 additional polygons with multiple reported parties preserved in Technical Details. |

Source inventory and checksums distinguish source row counts from installable polygons and named owners. For Washington, a parcel with no footprint on the maximum-zoom tile grid can be reported as SQLite-only if the source has no interior at that grid scale and independent quantization collapses it. The exact source geometry remains available for selection.

## Ownership validation

Run the county audit with its assessor package and the six installed statewide reference packages. The audit inventories primary, historical, and co-reported owner names, compares assessor title to public-land claims where polygons intersect, and keeps management roles and boundary uncertainty separate. The audit produces an aggregate report for delivery and a private review artifact containing original source names and IDs.

The signed revision 18 ownership configuration recognizes two uniquely attributable truncated labels for the Confederated Tribes of the Grand Ronde Community of Oregon. The reviewed-label generator checks that a substantial official name prefix resolves to exactly one registered public entity. It rejects ambiguous prefixes. Trust names without a beneficiary, unresolved district labels, and distinct agency claims are retained for source review.

| County | Assessor-to-public-land overlaps | Equivalent conflicts resolved against v0.9.4 | Supported title contradictions | Old warnings requiring more evidence |
| --- | ---: | ---: | ---: | ---: |
| Polk | 3,966 | 154 | 190 | 1,867 |
| Yamhill | 3,536 | 616 | 170 | 1,272 |
| Linn | 5,737 | 0 | 0 | 0 |
| Benton | 5,616 | 68 | 155 | 1,666 |

Linn has no published assessor names in its downloadable parcel source. Its zero contradictions therefore reflect missing title evidence. Among Yamhill’s existing v0.9.5 results, the signed update changes eight previously unresolved Grand Ronde comparisons to supported contradictions and keeps twelve boundary-limited comparisons unresolved.

[Signed ownership configuration and checksums](https://github.com/imissthefuhrer/Oregon-Land-Explorer/actions/runs/47606664302/artifacts/15968813303)

## Published counties

- [Polk County ZIP and verification evidence](https://github.com/imissthefuhrer/Oregon-Land-Explorer-Private-Data/releases/tag/expansion-v0.10.0-polk)
- [Yamhill County ZIP and verification evidence](https://github.com/imissthefuhrer/Oregon-Land-Explorer-Private-Data/releases/tag/expansion-v0.10.0-yamhill)

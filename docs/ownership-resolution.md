# Ownership resolution

Android and the county audit both execute the Java resolver in the app source.
Its tab-separated registry identifies a legal principal, administering agency,
named property, and ownership category. Oregon counties use their Census FIPS
suffixes. The municipality registry covers Census incorporated places, and
tribes retain their own sovereign identities. Agency prefixes, word
abbreviations, address annotations, and local-government name order are parsed
with controlled rules that require a registry match. The registry preserves
separate agency and site identifiers under a common jurisdiction.

Assessor ownership and agency surface or fee title are compared as title claims.
The ODF management layer contributes title only through its documented
`FeeTitleHolder` field. OPRD's owned-or-managed layer contributes agency evidence.
Administrative boundaries and historical records never supply competing current
title. For records with a common principal, different agencies may require
verification even though their names do not establish a title contradiction.
Separate supported legal principals can contradict one another. At boundaries,
differences within two metres of a record edge require more spatial evidence.
A supported contradiction still represents conflicting source claims and may
reflect different effective dates, mapped extents, or estate interests.

For a new county, run `python -m pytest tests/test_ownership_resolution.py` and
build the installation ZIP with `python -m pipeline.oregon_bundle`. Supply the
six statewide packages either in the bundle or via repeated `--public-land`
arguments. The builder audits the supplied county before assembling its ZIP and
writes an aggregate `.ownership-audit.json` beside it. Use `--ownership-review`
in a restricted workspace to retain original names, source keys, and review
cases. Keep this inventory and review file private. The county package schema is
unchanged.

Use `python -m pipeline.ownership.audit --output aggregate.json --county FIPS`
with existing ZIP and package paths for a read-only audit. Add repeated
`--county` arguments to require coverage. The reviewer can test an updated TSV
independently using `--rules`. Add verified entities and aliases in the registry
and run the same checks before shipping. V0.9.5 embeds the reviewed registry.
The existing signer can distribute a reviewed replacement without a new APK
with `java pipeline/ownership/SignRules.java VERIFIED.tsv REVISION output.olerules`
in the signing environment. Use a strictly increasing revision. On Android,
choose the signed `.olerules` file through **Region → Import .olepack from
Downloads**. The app verifies the installed APK signer's signature before
atomically activating the rules.

The audit is exhaustive over spatial records in the supplied archives. It counts
each positive-area assessor/agency or agency/agency intersection once.
Boundary-only contacts are excluded. Legacy conflicts are the pairwise
projection of the signed v0.9.4 property-sheet logic. Counts represent
intersecting record pairs and do not estimate the number of warnings observed
by users. Cases where canonical equivalence or principal/agency compatibility
resolves a legacy conflict are counted separately from cases that require
additional evidence. Owner retrieval dates are not effective title dates.
Names without verified identities retain their original strings for review.

Registry and source references

- [Oregon Secretary of State local government directory](https://sos.oregon.gov/blue-book/government/Pages/local.aspx)
- [Census TIGERweb incorporated places](https://tigerweb.geo.census.gov/tigerweb/)
- [Oregon tribal government directory](https://www.oregon.gov/odhs/tribal-affairs/Pages/tribes.aspx)
- [U.S. Forest Service administrative map](https://data.fs.usda.gov/geodata/rastergateway/data3/National/Chiefs_map.pdf)
- [Oregon State Land Board oversight of the Department of State Lands](https://www.oregon.gov/dsl/pages/state-land-board.aspx)
- [Portland Water Bureau relationship to the city](https://www.portland.gov/code/3/24/010)
- [Oregon Department of Forestry land-management dictionary](https://gisapps.odf.oregon.gov/data/metadata/LandManagementDictionary.pdf)
- [BLM Oregon and California Revested Lands](https://www.blm.gov/programs/natural-resources/forests-and-woodlands/oc-lands)

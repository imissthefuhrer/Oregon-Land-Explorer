# Oregon Land Explorer v0.9.5 ownership audit

The release audit reused the archived Marion, Clackamas, Lincoln, Tillamook,
and Clatsop packages, all six statewide public-land packages, the bundled
Gervais parcels, and the private Marion ownership overlay. It evaluated every
spatial row in those archives. All 115,870 Marion overlay rows linked to the
installed parcel data and passed the geometry and update-date checks. The
audit used the released registry with SHA-256
`23cc4e833fb3e16fbe7c476eb452cfafb2fb6364dc85f9078f1b8eb31882b289`.
[Private census and detailed inventory](https://github.com/imissthefuhrer/Oregon-Land-Explorer-Private-Data/actions/runs/47462218520/artifacts/15907467602).

| Census measure | Count |
|---|---:|
| Assessor parcel rows | 392,557 |
| Public-land spatial rows | 62,533 |
| Total spatial rows | 455,090 |
| Distinct raw labels across title, administration, named sites, and historical records | 168,647 |
| Distinct resolved identities | 9,837 |
| Distinct raw labels without a resolved identity | 158,379 |
| Assessor parcels missing a current name | 195,511 |
| Positive-area overlapping pairs evaluated | 178,690 |
| Pairwise warnings under signed v0.9.4 | 25,437 |
| Resolved as equivalent or compatible | 5,946 |
| Supported contradictions between source claims under v0.9.5 | 2,079 |
| Former warnings requiring additional evidence | 17,412 |

The 5,946 resolved pairs comprise 5,915 compatible principal and agency
relationships and 31 canonical naming equivalences. The 2,079 contradictory
pairs comprise 1,808 different recognized principals and 271 different reported
ownership types. These are supported disagreements between mapped records.
A title determination would require the underlying instruments and effective
dates. The 17,412 pairs needing more evidence comprise 6,930 boundary cases,
6,640 unresolved names, and 3,842 cases involving different agencies of a
shared principal. Management and historical comparisons are evaluated
separately from the v0.9.4 title-warning baseline.

The private review grouped cases by dataset pair, resolver reason, and identity
class. That review identified the documented relationship between the Oregon
State Land Board and the Department of State Lands. The engine now recognizes
that chain of authority. Distinct federal agencies such as the Forest Service
and BLM retain separate agency identities even where they share a federal
principal. Compound labels with conflicting jurisdiction cues remain open for
review. [Private discrepancy groups](https://github.com/imissthefuhrer/Oregon-Land-Explorer-Private-Data/actions/runs/47462988296/artifacts/15907832602) · [State Land Board authority](https://www.oregon.gov/dsl/pages/state-land-board.aspx).

| Classification change | Rows |
|---|---:|
| Unknown to public | 540 |
| Unknown to private | 223 |
| Unknown to tribal | 83 |
| Public to unknown | 921 |
| Public to private | 7 |
| Private to public | 1 |

The 1,775 changed classification outputs are counted separately from spatial
warnings. Changes to unknown include older public classifications for which
the new rules lack sufficient evidence to identify the owner as public. The
review reports retain the source labels, role, source record IDs, and reason
for every remaining discrepancy. The audit has no independent title reference
for measuring whether every v0.9.4 classification was correct. Private names
remain in the private report.

Four data-driven pipeline tests passed, including a future-county package
fixture, held-out municipal and agency name formats, and independently updated
rules. The signed Android build passed ten offline regressions, including
correct attribution of title roles, map selection, and signed rule-update
validation. The build compared all pre-existing assets byte for byte and
verified the APK signer against signed v0.9.4. The next five counties remain
the independent real-data validation set. [Signed build and Android regressions](https://github.com/imissthefuhrer/Oregon-Land-Explorer/actions/runs/47462188157).

The release APK SHA-256 is
`2fcc3519256d00054d7686b07a2e997da65d3f4eefda43c8529480b430cc1728`.
[Signed APK and independent rules update](https://github.com/imissthefuhrer/Oregon-Land-Explorer/actions/runs/47462188157/artifacts/15908286592).

The full five-county Android 15 upgrade preserved the registry and all 179
installed package files byte for byte. The emulator passed the existing
statewide zoom, coastline, inland water, parcel selection, GPS, and navigation
memory regression in airplane mode. Physical-phone verification was outside
this run. [Five-county upgrade and navigation evidence](https://github.com/imissthefuhrer/Oregon-Land-Explorer-Private-Data/actions/runs/47462282106/artifacts/15908691465).

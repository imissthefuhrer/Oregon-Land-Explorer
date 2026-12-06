import json
import sqlite3
from zipfile import ZipFile

import pytest

from pipeline.ownership import audit


@pytest.fixture(scope="module")
def engine():
    with audit.resolver(audit.RULES) as bridge:
        yield bridge


def check(engine, a, b, expected, role="TITLE", interior=True):
    assert engine.compare(audit.Claim(a), audit.Claim(b, role), interior) == expected


def test_held_out_county_and_municipal_formats(engine):
    for name, expected in [
        ("COUNTY OF HARNEY", "us-or:c025"), ("MALHEUR, COUNTY OF", "us-or:c045"),
        ("PRAIRIE CITY, CITY OF", "us-or:city-prairie-city"),
        ("TOWN OF BONANZA", "us-or:city-bonanza"), ("City of Enterprise", "us-or:city-enterprise"),
    ]:
        assert engine.identify(audit.Claim(name))[0] == expected
    for name in ["COUNTY OF SOMEWHERE", "CITY OF ENTERPRISE WATER DISTRICT", "ODFODSL", "UNLISTED SCHOOL DISTRICT"]:
        assert not engine.identify(audit.Claim(name))[0]


def test_relationships_keep_principal_agency_and_named_property_separate(engine):
    check(engine, "United States", "Siuslaw National Forest", ("COMPATIBLE", "PRINCIPAL_AND_AGENCY"))
    check(engine, "United States", "Fremont-Winema National Forest", ("COMPATIBLE", "PRINCIPAL_AND_AGENCY"))
    check(engine, "USDA", "U.S.F.S.", ("COMPATIBLE", "PRINCIPAL_AND_AGENCY"))
    check(engine, "Oregon State Land Board", "Dept. of State Lands", ("COMPATIBLE", "PRINCIPAL_AND_AGENCY"))
    check(engine, "City of Enterprise Public Works Department", "Enterprise City Of", ("COMPATIBLE", "PRINCIPAL_AND_AGENCY"))
    check(engine, "City of Enterprise Public Works Department", "County of Wallowa", ("CONTRADICTION", "DIFFERENT_PRINCIPALS"))
    check(engine, "State of Oregon DAS Example State Hospital", "DAS", ("COMPATIBLE", "PRINCIPAL_AND_AGENCY"))
    check(engine, "State of Oregon WILLAMETTE NATIONAL FOREST", "USFS", ("INSUFFICIENT", "UNRESOLVED_NAME"))
    check(engine, "United States Mineral Rights", "State of Oregon", ("INSUFFICIENT", "DIFFERENT_INTEREST"))
    check(engine, "Oregon State of and Example Farms LLC", "OPRD", ("INSUFFICIENT", "UNRESOLVED_NAME"))
    check(engine, "USFS", "BLM", ("INSUFFICIENT", "DISTINCT_AGENCIES"))
    check(engine, "State of Oregon", "OPRD", ("COMPATIBLE", "TITLE_AND_MANAGEMENT"), "OWNED_OR_MANAGED")
    check(engine, "OREGON STATE OF", "US GOVERNMENT", ("CONTRADICTION", "DIFFERENT_PRINCIPALS"))
    check(engine, "OREGON STATE OF", "US GOVERNMENT", ("INSUFFICIENT", "BOUNDARY_SCOPE"), interior=False)
    check(engine, "Confederated Tribes of Warm Springs", "United States", ("CONTRADICTION", "PUBLIC_PRIVATE"))
    check(engine, "Family Timber LLC", "US Government", ("INSUFFICIENT", "NO_COMPARABLE_TITLE"), "MANAGEMENT")
    check(engine, "Family Timber LLC", "US Government", ("INSUFFICIENT", "HISTORICAL_ONLY"), "HISTORICAL")
    check(engine, "ODF AND EXAMPLE FAMILY", "ODF", ("INSUFFICIENT", "UNRESOLVED_NAME"))
    assert engine.identify(audit.Claim("Example Person", classification="individual"))[1:] == ("individual", "PRIVATE")


def test_configuration_extension_without_app_code(engine, tmp_path):
    rules = tmp_path / "ownership.tsv"
    rules.write_text(audit.RULES.read_text() +
                     "or:snow-district\tpublic-body\tor:snow-district\t\t\tPUBLIC\tExample Snow District|ESD\n")
    assert engine.identify(audit.Claim("ESD"))[0] == ""
    with audit.resolver(rules) as expanded:
        check(expanded, "Example Snow District", "ESD", ("NAMING", "SAME_CANONICAL_ENTITY"))


def test_reviewed_agency_abbreviations_keep_private_and_joint_names_separate(tmp_path):
    from pathlib import Path
    from pipeline.ownership.extend_rules import agency_variants, extend

    config = json.loads(Path("regions/ownership-v0100-labels.json").read_text())
    rules = tmp_path / "updated.tsv"
    extend(audit.RULES, config, rules)
    with audit.resolver(rules) as bridge:
        assert bridge.identify(audit.Claim("STATE OF OREGON PRKS/REC DEPT"))[0] == "us-or:oprd"
        assert bridge.identify(audit.Claim("PRKS/REC DEPT LLC"))[0] == "private:prks rec dept llc"
        assert bridge.identify(audit.Claim("OREGON DEPT OF TRANS AND EXAMPLE LLC"))[1] == "unresolved-joint"
    registry = {
        "a": ["a", "agency", "", "", "", "PUBLIC", "Parks And Recreation Department"],
        "b": ["b", "agency", "", "", "", "PUBLIC", "Parks Recreation Department"],
    }
    assert "prks recreation department" not in agency_variants(registry, {"parks": ["prks"]})


def package(tmp_path, manifest, rows):
    path = tmp_path / (manifest["id"] + ".sqlite")
    with sqlite3.connect(path) as db:
        db.execute("CREATE TABLE parcels (parcel_key, properties, geometry)")
        db.executemany("INSERT INTO parcels VALUES (?, ?, ?)", [
            (f"{manifest['county']}:{index}", json.dumps(fields), json.dumps(geometry))
            for index, (fields, geometry) in enumerate(rows)
        ])
    archive = path.with_suffix(".olepack")
    with ZipFile(archive, "w") as output:
        output.writestr("manifest.json", json.dumps(manifest))
        output.write(path, "parcels.sqlite")
    return archive


def polygon(west, east):
    return {"type": "Polygon", "coordinates": [[[west, 44], [east, 44], [east, 44.1], [west, 44.1], [west, 44]]]}


def test_end_to_end_archive_audit_with_future_county(tmp_path):
    old, adjacent = polygon(-123.2, -123.1), polygon(-123.1, -123.0)
    archives = [package(tmp_path, {
        "id": "future-county", "kind": "parcels", "county": "41025",
    }, [({"OWNERNAME": "Siuslaw National Forest", "OWNER_SECONDARY": "Separate Party LLC"}, old),
        ({"OWNERNAME": "Private Timber LLC"}, adjacent)])]
    for layer in sorted(audit.LAYERS):
        archives.append(package(tmp_path, {"id": layer, "county": "41000", "kind": "public-land",
            "parcel_source": "fixture", "land_relation": "surface-ownership" if layer == "oregon-usfs" else "management"
        }, [({"agency": "USFS"}, old)] if layer == "oregon-usfs" else []))
    output = tmp_path / "aggregate.json"
    review = tmp_path / "private.jsonl"
    report = audit.audit(archives, output, review=review, required_counties=["41025"])
    assert report["counts"]["spatial_records"] == 3
    assert report["counts"]["spatial_pairs"] == 1
    assert report["counts"]["v094_conflict_pairs"] == 1
    assert report["counts"]["equivalent_false_conflicts_resolved"] == 1
    assert report["by_source"]["future-county"]["CO_REPORTED_OWNER:corporate:PRIVATE"] == 1
    assert report["counts"].get("remaining_title_contradictions", 0) == 0
    assert "Private Timber LLC" not in output.read_text()
    assert "Private Timber LLC" in review.read_text()
    assert "Separate Party LLC" in review.read_text()

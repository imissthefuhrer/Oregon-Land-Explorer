"""Recover Benton owner-party records and Tillamook certified-roll names."""
import argparse
import json
import re
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from pathlib import Path

from shapely import make_valid
from shapely.geometry import shape

from .enrichment import build, parcel_rows
from ..county import request
from ..oregon_layers import inventory, native_polygon_rows
from ..packages import sha


BENTON_SOURCE = "https://gis.co.benton.or.us/arcgis/rest/services/Public/TaxlotOwners/FeatureServer/0"
TILLAMOOK_SOURCE = "https://www.tillamookcounty.gov/DocumentCenter/View/15912/Real-Roll-2026-27-txt"


def identifier(value):
    return str(value or "").strip().upper()


def source_name(value):
    name = str(value or "").strip()
    return name if name.casefold() not in {"", "unknown", "not available", "withheld", "n/a", "none", "null"} else ""


def names(values):
    return sorted({name.casefold(): name for name in sorted(filter(None, values))}.values(), key=str.casefold)


def equivalent_boundary(left, right):
    if left.equals_exact(right, tolerance=2e-7, normalize=True):
        return True
    if not left.intersects(right):
        return False
    # Compare the footprint in both directions. This tolerates reprojection and
    # small edits without allowing a fragment or a differently shaped account.
    overlap = left.intersection(right).area
    return overlap > 0 and overlap >= .98 * max(left.area, right.area)



def benton_generic_interest(identity):
    """The party view writes 0000 where the parcel layer marks an S interest."""
    lot, ortaxlot = identity
    match = re.fullmatch(r"(02[0-9.A-Z-]+--)S[0-9]{3}([0-9]{5})", ortaxlot)
    if match and lot.endswith(match[2]):
        return lot, match[1] + "0000" + match[2]
    return None


def download_benton(base, destination, geometry_directory):
    """Take a complete attribute extract and fetch geometry only for shared lot keys."""
    query = BENTON_SOURCE + "/query"
    oid, ids = inventory(query, {"where": "1=1"})
    if oid != "OBJECTID":
        raise ValueError("Unexpected Benton object ID field")
    fields = "OBJECTID,MapTaxlot,ORTaxlot,Account_Num,Party_Name,In_Care_Of"
    geometry_directory.mkdir(parents=True, exist_ok=True)
    lots = {(identifier(props.get("TAXLOT")), identifier(props.get("ORTAXLOT")))
            for _, props, _ in parcel_rows(base)}
    lots.update(filter(None, map(benton_generic_interest, list(lots))))

    def page(batch, geometry=False):
        features = request(query, where="1=1", objectIds=",".join(map(str, batch)),
                           outFields=oid if geometry else fields, outSR=4326,
                           returnGeometry="true" if geometry else "false", f="json")["features"]
        if len(features) != len(batch) or {f["attributes"][oid] for f in features} != set(batch):
            raise ValueError("Benton page does not match its requested object IDs")
        return features

    def attributes(offset):
        response = request(query, where="1=1", outFields=fields, returnGeometry="false",
                           orderByFields=oid, resultOffset=offset, resultRecordCount=1000)
        return [f["attributes"] for f in response["features"]]

    with ThreadPoolExecutor(max_workers=4) as workers:
        rows = [row for group in workers.map(attributes, range(0, len(ids), 1000)) for row in group]
        if len(rows) != len(ids) or {row[oid] for row in rows} != set(ids):
            raise ValueError("Benton attribute pages do not match the full object ID inventory")
        destination.write_text(json.dumps({
            "url": BENTON_SOURCE, "retrieved_at": datetime.now(timezone.utc).isoformat(), "rows": rows,
        }))
        spatial_ids = [r[oid] for r in rows if (identifier(r["MapTaxlot"]), identifier(r["ORTaxlot"])) in lots]

        def save(batch):
            output = geometry_directory / (str(batch[0]) + ".json")
            output.write_text(json.dumps(page(batch, geometry=True), separators=(",", ":")))

        list(workers.map(save, (spatial_ids[i:i+100] for i in range(0, len(spatial_ids), 100))))

def benton_boundaries(directories):
    for path in sorted(path for directory in directories for path in directory.glob("*.json")):
        response = {
            "geometryType": "esriGeometryPolygon", "spatialReference": {"wkid": 4326},
            "objectIdFieldName": "OBJECTID", "fields": [{"name": "OBJECTID", "type": "esriFieldTypeOID"}],
            "features": json.loads(path.read_text()),
        }
        for item in native_polygon_rows(response, "OBJECTID")["features"]:
            geometry = item["geometry"]
            yield item["id"], make_valid(shape(geometry)) if geometry else None


def recover_benton(base, source, geometry_directories):
    inventory = json.loads(source.read_text())
    rows = inventory["rows"]
    if inventory["url"].rstrip("/") != BENTON_SOURCE or len(rows) != len({r["OBJECTID"] for r in rows}):
        raise ValueError("Benton source inventory is invalid")
    installed = defaultdict(list)
    interests = defaultdict(list)
    original = {}
    for key, props, geometry in parcel_rows(base):
        identity = identifier(props.get("TAXLOT")), identifier(props.get("ORTAXLOT"))
        if all(identity):
            record = key, make_valid(shape(json.loads(geometry)))
            installed[identity].append(record)
            generic = benton_generic_interest(identity)
            if generic:
                interests[generic].append(record)
            original[key] = props
    counts = Counter(source_rows=len(rows))
    staged = {}
    for row in rows:
        identity = identifier(row["MapTaxlot"]), identifier(row["ORTaxlot"])
        exact = installed.get(identity)
        candidates = exact or interests.get(identity)
        if not candidates:
            counts["source_rows_without_installed_taxlot_pair"] += 1
            continue
        staged[row["OBJECTID"]] = row, candidates, bool(exact)
    matches = defaultdict(list)
    normalized_matches = set()
    seen = set()
    for source_id, geometry in benton_boundaries(geometry_directories):
        if source_id in seen or source_id not in staged:
            raise ValueError(f"Unexpected Benton geometry record ID {source_id}")
        seen.add(source_id)
        row, candidates, exact = staged[source_id]
        spatial = [key for key, polygon in candidates if geometry is not None and equivalent_boundary(polygon, geometry)]
        if len(spatial) != 1:
            counts["source_rows_ambiguous_geometry" if spatial else "source_rows_geometry_mismatch"] += 1
            continue
        key = spatial[0]
        matches[key].append(row)
        if not exact:
            counts["source_rows_matched_after_suffix_normalization"] += 1
            normalized_matches.add(key)
    if seen != set(staged):
        raise ValueError("Benton party geometry extract does not cover the matching source IDs")

    updates = {}
    for key, candidates in matches.items():
        unique = {(identifier(r["Account_Num"]), source_name(r["Party_Name"]), source_name(r["In_Care_Of"])) for r in candidates}
        counts["exact_duplicate_party_rows"] += len(candidates) - len(unique)
        counts["matched_source_rows"] += len(candidates)
        parties = names(party for _, party, _ in unique)
        contacts = names(contact for _, _, contact in unique)
        if not parties:
            counts["matched_taxlots_without_party_names"] += 1
            continue
        existing = original[key]
        old_names = names([existing.get("OWNERNAME"), *existing.get("OWNER_PARTIES", [])])
        if {name.casefold() for name in old_names} - {name.casefold() for name in parties}:
            # Prior matches that cannot be reproduced from the current spatial join
            # remain in the base until their identities can be reconciled.
            counts["parcels_with_legacy_parties_to_reconcile"] += 1
            continue
        counts["newly_named_parcels"] += not old_names
        counts["parcels_matched_after_suffix_normalization"] += key in normalized_matches
        counts["parcels_with_additional_party_names"] += bool(set(parties) - set(old_names))
        accounts = sorted({account for account, _, _ in unique if account})
        counts["parcels_with_multiple_accounts"] += len(accounts) > 1
        match_basis = (
            "Matched county tax lot, normalized special-interest suffix and polygon."
            if key in normalized_matches else "Matched both tax-lot identifiers and polygon."
        )
        updates[key] = {
            "OWNERNAME": None, "OWNER_PARTIES": parties, "OWNER_CONTACTS": contacts,
            "owner_source": BENTON_SOURCE, "owner_match_status": "matched",
            "owner_data_status": "County GIS reports party names without ownership roles or a snapshot date. "
                                 + match_basis + " Accounts " + ", ".join(accounts) + ".",
        }
    return updates, dict(counts), {"label": "Benton County GIS owner parties", "url": BENTON_SOURCE,
                                    "source_rows": len(rows), "attributes_sha256": sha(source),
                                    "retrieved_at": inventory.get("retrieved_at")}


def tillamook_roll(path):
    """Parse the 2026 report's labeled account headers and fixed owner column."""
    counts = Counter()
    rows = defaultdict(set)
    account, lot, status = "", "", ""
    report_year = set()
    with path.open(encoding="ascii") as stream:
        for line in stream:
            if match := re.search(r"FOR ASSESSMENT YEAR (\d+) +RUN DATE: (\d+/\d+/\d+)", line):
                report_year.add(match.groups())
            if line.startswith("  ACCOUNT#"):
                account = identifier(line[12:50])
                lot, status = "", ""
                counts["account_headers"] += 1
            elif line.startswith("  MAP#"):
                display_lot = identifier(line[12:50])
                lot = display_lot.replace("-", "") if re.fullmatch(
                    r"[0-9][NS][0-9]{4}-[0-9A-Z]{2}-[0-9]{5}", display_lot
                ) else ""
                status = line.partition("ACCT STATUS:")[2].strip()
                counts["map_headers"] += 1
            elif line.startswith("  OWNER:"):
                if line[50:61] != "LEGAL DESC:":
                    raise ValueError("Tillamook roll owner column shifted")
                counts["owner_headers"] += 1
                name = source_name(line[10:50])
                if account.isascii() and account.isdecimal() and lot and name and status == "ACTIVE":
                    rows[(lot, str(int(account)))].add(name)
                    counts["active_named_rows"] += 1
                else:
                    counts["inactive_or_incomplete_rows"] += 1
                account, lot, status = "", "", ""
    if report_year != {("2026", "10/2/2026")} or not (
        counts["account_headers"] == counts["map_headers"] == counts["owner_headers"] >= 30000
    ):
        raise ValueError("Tillamook certified roll inventory failed")
    return rows, counts


def recover_tillamook(base, source):
    rows, counts = tillamook_roll(source)
    installed = defaultdict(list)
    for key, props, _ in parcel_rows(base):
        account = identifier(props.get("TAXACCT"))
        lot = identifier(props.get("TAXLOT"))
        if account.isascii() and account.isdecimal() and lot:
            installed[(lot, str(int(account)))].append((key, props))
        else:
            counts["installed_rows_without_usable_account_and_lot"] += 1
    updates = {}
    for identity, parties in rows.items():
        candidates = installed.get(identity, [])
        if len(candidates) != 1 or len(parties) != 1:
            counts["source_keys_missing_from_install" if not candidates else "ambiguous_source_or_base_keys"] += 1
            continue
        (key, existing), = candidates
        party, = parties
        counts["updated_historical_records"] += bool(existing.get("REPORTED_OWNERNAME"))
        counts["parcels_with_newly_reported_names"] += not (existing.get("OWNERNAME") or existing.get("REPORTED_OWNERNAME"))
        updates[key] = {
            "OWNERNAME": party, "owner_data_as_of": "2026-10-02", "owner_source": TILLAMOOK_SOURCE,
            "owner_match_status": "matched",
            "owner_data_status": "County 2026–27 real-property assessment roll. Matched tax lot and account.",
        }
    return updates, dict(counts), {
        "url": TILLAMOOK_SOURCE, "label": "Tillamook County 2026–27 real-property roll",
        "source_updated_at": "2026-10-02T00:00:00Z", "input_sha256": sha(source),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("county", choices=["Benton", "Tillamook"])
    parser.add_argument("base", type=Path, help="SQLite payload from the installed parcel package")
    parser.add_argument("source", type=Path, help="County source extract or roll")
    parser.add_argument("output", type=Path)
    parser.add_argument("--party-geometry", type=Path, action="append", help="Benton geometry pages directory")
    parser.add_argument("--download-benton", action="store_true")
    args = parser.parse_args()
    if args.county == "Benton":
        if args.party_geometry is None:
            parser.error("Benton requires --party-geometry")
        if args.download_benton:
            if len(args.party_geometry) != 1:
                parser.error("Benton download requires one geometry destination")
            download_benton(args.base, args.source, args.party_geometry[0])
        recovered = recover_benton(args.base, args.source, args.party_geometry)
        county = "41003"
    else:
        recovered = recover_tillamook(args.base, args.source)
        county = "41057"
    build(args.base, args.output, county, args.county, *recovered)


if __name__ == "__main__":
    main()

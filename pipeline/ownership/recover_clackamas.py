"""Link Clackamas owner names and classification to the installed CMap parcels."""
import argparse
import json
import re
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from pathlib import Path

from shapely import from_geojson, make_valid
from shapely.geometry import shape

from .enrichment import build, parcel_rows
from .recover_county import equivalent_boundary, source_name
from ..county import request
from ..oregon_layers import inventory
from ..packages import sha


PORTLAND = "https://www.portlandmaps.com/arcgis/rest/services/Public/Taxlots/MapServer/0"
PORTLAND_METADATA = "https://www.portlandmaps.com/metadata/index.cfm?LayerID=52065&action=DisplayLayer"
METRO = "https://services2.arcgis.com/McQ0OlIABe29rJJy/arcgis/rest/services/Taxlots_%28Public%29/FeatureServer/3"
PORTLAND_FIELDS = "OBJECTID,STATE_ID,TLID,RNO,PROPERTYID,OWNER1,OWNER2,OWNER3,COUNTY,SOURCE"
METRO_FIELDS = "FID,TLID,PRIMACCNUM,ALTACCNUM,ORTAXLOT,PUBLIC_OWN,OWNERTYPE,COUNTY"
PUBLIC_TYPES = {"CITY", "COUNTY", "STATE", "FEDERAL", "SCHOOL", "OTHER"}
CARE_OF = re.compile(r"^C\s*/\s*O\b[ :]*", re.IGNORECASE)
PLACEHOLDERS = {"CONFIDENTIAL", "REDACTED", "OWNER WITHHELD", "UNAVAILABLE", "OWNER",
                "CURRENT OWNER", "OWNER OF RECORD", "CURRENT OCCUPANT", "OWNER OCCUPANT",
                "OWNERSHIP UNKNOWN", "NO OWNER", "UNASSIGNED"}


def identity(lot, account):
    lot = "".join(str(lot or "").upper().split())
    account = str(account or "").strip()
    return (lot, account) if lot and re.fullmatch(r"[0-9]{8}", account) and int(account) else None


def portland_identity(row):
    state = identity(row["STATE_ID"], row["RNO"])
    return state if state == identity(row["TLID"], row["RNO"]) else None


def metro_classification(row):
    category = row["OWNERTYPE"]
    flag = row["PUBLIC_OWN"]
    if flag == 1 and category in PUBLIC_TYPES:
        return "public"
    if flag == 0 and category == "PRIVATE":
        return "private"
    return None


def download_source(url, fields, destination):
    parameters = {"where": "COUNTY = 'C'"}
    query = url + "/query"
    oid, ids = inventory(query, parameters)
    meta = request(url)

    def page(offset):
        data = request(query, **parameters, returnGeometry="false", orderByFields=oid,
                       outFields=fields, resultOffset=offset, resultRecordCount=1000)
        return [feature["attributes"] for feature in data["features"]]

    with ThreadPoolExecutor(max_workers=4) as pool:
        rows = [row for batch in pool.map(page, range(0, len(ids), 1000)) for row in batch]
    if len(rows) != len(ids) or {r[oid] for r in rows} != set(ids):
        raise ValueError("Clackamas extract disagrees with its source inventory")
    destination.write_text(json.dumps({
        "url": url, "meta": meta, "rows": rows,
        "retrieved_at": datetime.now(timezone.utc).isoformat(),
    }))


def installed_index(base):
    records = defaultdict(list)
    for key, props, raw in parcel_rows(base):
        candidate = identity(props.get("TAXLOT"), props.get("parcel_number"))
        if candidate:
            records[candidate].append((key, raw))
    return records


def verified_source(path, url, oid):
    data = json.loads(path.read_text())
    rows = data["rows"]
    if url != data["url"] or len(rows) != len({r[oid] for r in rows}):
        raise ValueError("Unexpected Clackamas source or duplicate object IDs")
    if any(row.get("COUNTY", "C") != "C" for row in rows):
        raise ValueError("Unexpected county found in Clackamas extract")
    return data


def spatial_check(installed, source, cache):
    """Check geographic samples and resolve repeated identities by a unique footprint."""
    sampled = {}
    required = set()
    for identifiers, candidates in source.items():
        base = installed.get(identifiers, [])
        if len(candidates) != 1 or len(base) != 1:
            if base:
                required.update(x["OBJECTID"] for x in candidates)
            continue
        row, = candidates
        # Clackamas map grid is spread over multiple townships and ranges.
        sampled.setdefault(identifiers[0][:3], (row["OBJECTID"], base[0][1]))
    required.update(oid for oid, _ in sampled.values())

    if cache.exists():
        archive = json.loads(cache.read_text())
    else:
        archive = {}
        ids = sorted(required)
        for offset in range(0, len(ids), 60):
            group = ids[offset:offset + 60]
            page = request(PORTLAND + "/query", where="COUNTY = 'C'",
                           objectIds=",".join(map(str, group)), outFields="OBJECTID", returnGeometry="true",
                           outSR=4326, f="geojson")
            for feature in page["features"]:
                archive[str(feature["properties"]["OBJECTID"])] = feature["geometry"]
        cache.write_text(json.dumps(archive))
    if set(map(int, archive)) != required:
        raise ValueError("Clackamas spatial-check IDs were incomplete or extraneous")
    shapes = {int(oid): make_valid(shape(geometry)) for oid, geometry in archive.items() if geometry}
    reports = dict(spatial_samples=len(sampled), spatial_samples_equivalent=0, spatial_samples_same_location=0)
    for oid, raw in sampled.values():
        base = from_geojson(raw)
        other = shapes[oid]
        if other.intersects(base.representative_point()) and base.intersects(other.representative_point()):
            reports["spatial_samples_same_location"] += 1
        if equivalent_boundary(base, other):
            reports["spatial_samples_equivalent"] += 1
    if len(sampled) < 10 or reports["spatial_samples_same_location"] < .95 * len(sampled):
        raise ValueError("The Portland tax-lot and account crosswalk did not validate geographically")
    return shapes, reports


def owner_attributes(row, counts):
    first = source_name(row["OWNER1"])
    if not first or first.upper() in PLACEHOLDERS:
        counts["blank_or_placeholder_owner"] += 1
        return {}
    update = {
        "OWNERNAME": first, "owner_source": PORTLAND, "owner_match_status": "matched",
        "owner_data_status": "PortlandMaps regional taxlots, supplied by Metro. Matched the county tax lot and assessor account. "
                             "The publisher does not give an effective date for each owner.",
    }
    for field in ("OWNER2", "OWNER3"):
        line = source_name(row[field])
        if not line:
            continue
        counts["additional_owner_record_lines"] += 1
        if CARE_OF.match(line) and CARE_OF.sub("", line):
            update.setdefault("OWNER_CONTACTS", []).append(CARE_OF.sub("", line))
        else:
            # Publisher defines these as additional text lines, which can be
            # continuations of the primary label. Retain them without splitting a name.
            update["owner_data_status"] += f"\nPublisher owner record line {field[-1]}: {line}"
    return update


def recover(base, portland_path, metro_path, spatial_cache):
    portland = verified_source(portland_path, PORTLAND, "OBJECTID")
    metro = verified_source(metro_path, METRO, "FID")
    installed = installed_index(base)
    source = defaultdict(list)
    counts = Counter(portland_rows=len(portland["rows"]), metro_rows=len(metro["rows"]))
    for row in portland["rows"]:
        crosswalk = portland_identity(row)
        if crosswalk:
            source[crosswalk].append(row)
        else:
            counts["portland_rows_without_valid_assessor_key"] += 1

    shapes, spatial = spatial_check(installed, source, spatial_cache)
    updates = {}
    for identifiers, candidates in source.items():
        base_matches = installed.get(identifiers, [])
        if not base_matches:
            counts["portland_rows_without_installed_match"] += len(candidates)
            continue
        if len(candidates) == len(base_matches) == 1:
            row, = candidates
            (key, _), = base_matches
            updates.update({key: update} if (update := owner_attributes(row, counts)) else {})
            continue
        matched = defaultdict(list)
        for row in candidates:
            other = shapes.get(row["OBJECTID"])
            keys = [key for key, raw in base_matches if other is not None and equivalent_boundary(from_geojson(raw), other)]
            if len(keys) == 1:
                matched[keys[0]].append(row)
            else:
                counts["portland_rows_spatially_ambiguous"] += 1
        for key, rows in matched.items():
            signatures = {tuple(row[field] for field in ("OWNER1", "OWNER2", "OWNER3")) for row in rows}
            if len(signatures) == 1:
                if update := owner_attributes(rows[0], counts):
                    counts["named_rows_reconciled_spatially"] += 1
                    updates[key] = update
            else:
                counts["portland_rows_conflicting_same_footprint"] += len(rows)

    metro_by_key = defaultdict(list)
    for row in metro["rows"]:
        crosswalk = identity(row["TLID"], row["PRIMACCNUM"])
        if crosswalk:
            metro_by_key[crosswalk].append(row)
    for identifiers, candidates in metro_by_key.items():
        base_matches = installed.get(identifiers, [])
        if len(candidates) != 1 or len(base_matches) != 1:
            continue
        category = metro_classification(candidates[0])
        if not category:
            continue
        counts[f"metro_validated_{category}"] += 1
        (key, _), = base_matches
        if key not in updates:
            counts[f"metro_gap_fill_{category}"] += 1
            updates[key] = {
                "ownership_class": category, "owner_source": METRO, "owner_match_status": "matched",
                "owner_data_status": "Metro RLIS tax-lot classification. "
                                     f"OWNERTYPE {candidates[0]['OWNERTYPE']}, PUBLIC_OWN {candidates[0]['PUBLIC_OWN']}.",
            }
    counts.update(spatial)
    return updates, dict(counts), {
        "label": "PortlandMaps assessor-derived owners and Metro RLIS",
        "url": PORTLAND, "publisher_metadata": PORTLAND_METADATA,
        "portland_extracted_at": portland.get("retrieved_at"),
        "portland_extract_sha256": sha(portland_path), "spatial_check_sha256": sha(spatial_cache),
        "metro_source": METRO, "metro_extract_sha256": sha(metro_path),
        "metro_editing_info": metro["meta"].get("editingInfo"),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("base", type=Path)
    parser.add_argument("portland", type=Path)
    parser.add_argument("metro", type=Path)
    parser.add_argument("spatial_cache", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--download", action="store_true")
    args = parser.parse_args()
    if args.download:
        download_source(PORTLAND, PORTLAND_FIELDS, args.portland)
        download_source(METRO, METRO_FIELDS, args.metro)
    result = recover(args.base, args.portland, args.metro, args.spatial_cache)
    build(args.base, args.output, "41005", "Clackamas", *result)


if __name__ == "__main__":
    main()

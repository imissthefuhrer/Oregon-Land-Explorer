"""Stage digest-based Android spot checks from a prepared Clackamas package."""
import argparse
import hashlib
import json
import sqlite3
from pathlib import Path

from shapely import from_geojson


def fixtures(base, enrichment):
    pending = {"named", "additional-line", "unresolved"}
    with sqlite3.connect(base) as db:
        db.execute("ATTACH DATABASE ? AS owners", (str(enrichment),))
        for key, geometry, raw in db.execute("""
            SELECT parcel_key,geometry,attributes FROM parcels
            LEFT JOIN owners.enrichment USING(parcel_key)
        """):
            props = json.loads(raw) if raw else {}
            name = props.get("OWNERNAME")
            status = props.get("owner_data_status", "")
            case = ("additional-line" if "record line" in status else "named") if name else "unresolved"
            if case not in pending:
                continue
            point = from_geojson(geometry).representative_point()
            pending.remove(case)
            yield {
                "case": case, "key": key, "lat": point.y, "lon": point.x,
                "owner_sha256": hashlib.sha256(name.encode()).hexdigest() if name else None,
                "additional_line": case == "additional-line",
            }
            if not pending:
                break
    if pending:
        raise ValueError(f"Missing Clackamas test data for {sorted(pending)}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("base", type=Path)
    parser.add_argument("owners", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    args.output.write_text(json.dumps(list(fixtures(args.base, args.owners))))


if __name__ == "__main__":
    main()

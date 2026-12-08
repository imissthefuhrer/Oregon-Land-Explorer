"""Stage key and name-digest checks from the exact data that will be installed."""
import argparse
import hashlib
import json
import sqlite3
from collections import Counter
from pathlib import Path

from shapely.geometry import shape


def cases(db_path, owners_path, county):
    seen = Counter()
    wanted = {"benton": {"new-parties", "multiple-parties", "care-of", "missing"},
              "tillamook": {"new-owner", "replaced-owner", "missing"}}[county]
    with sqlite3.connect(db_path) as db:
        db.execute("ATTACH DATABASE ? AS overlay", (str(owners_path),))
        for key, properties, geometry, raw in db.execute("""
            SELECT parcel_key,properties,geometry,attributes FROM parcels
            LEFT JOIN overlay.enrichment USING(parcel_key)
        """):
            props = json.loads(properties)
            data = json.loads(raw) if raw else {}
            previous = props.get("OWNERNAME") or props.get("REPORTED_OWNERNAME") or props.get("OWNER_PARTIES")
            owner = data.get("OWNERNAME")
            parties = data.get("OWNER_PARTIES", [])
            contacts = data.get("OWNER_CONTACTS", [])
            types = []
            if parties and not previous:
                types.append("new-parties")
            if 2 <= len(parties) <= 10:
                types.append("multiple-parties")
            if contacts:
                types.append("care-of")
            if owner:
                types.append("replaced-owner" if previous else "new-owner")
            if not previous and not raw:
                types.append("missing")
            for case in set(types) & wanted - seen.keys():
                point = shape(json.loads(geometry)).representative_point()
                seen[case] += 1
                yield {"case": case, "key": key, "lat": point.y, "lon": point.x,
                       "owner": digest(owner), "parties": digest("\n".join(parties)),
                       "contacts": digest("\n".join(contacts))}
            if set(seen) == wanted:
                break
    if set(seen) != wanted:
        raise ValueError(f"Missing {county} acceptance cases {wanted - set(seen)}")


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest() if value else None


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("benton_base", type=Path)
    parser.add_argument("benton_owners", type=Path)
    parser.add_argument("tillamook_base", type=Path)
    parser.add_argument("tillamook_owners", type=Path)
    args = parser.parse_args()
    args.output.write_text(json.dumps([
        *cases(args.benton_base, args.benton_owners, "benton"),
        *cases(args.tillamook_base, args.tillamook_owners, "tillamook"),
    ]))


if __name__ == "__main__":
    main()

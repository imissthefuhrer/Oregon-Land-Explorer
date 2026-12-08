"""Build attribute-only, geometry-bound county ownership packages."""
import hashlib
import json
import sqlite3
from collections import Counter
from pathlib import Path

from ..owners import APPLICATION_ID
from ..packages import finish, sha


TEXT_FIELDS = {
    "OWNERNAME", "REPORTED_OWNERNAME", "ownership_class", "owner_data_status",
    "owner_data_as_of", "owner_source", "historical_owner_source", "owner_match_status",
}
LIST_FIELDS = {"OWNER_PARTIES", "OWNER_CONTACTS"}


def validate_attributes(attributes):
    if not attributes or set(attributes) - TEXT_FIELDS - LIST_FIELDS:
        raise ValueError("Unexpected ownership attributes")
    for key, value in attributes.items():
        if key in LIST_FIELDS:
            if not isinstance(value, list) or len(value) > 4096 or any(
                not isinstance(part, str) or not 0 < len(part) <= 1024 for part in value
            ):
                raise ValueError(f"Invalid list for {key}")
        elif value is None and key == "OWNERNAME":
            continue
        elif not isinstance(value, str) or not 0 < len(value) <= 4096:
            raise ValueError(f"Invalid text for {key}")


def geometry_hash(geometry):
    return hashlib.sha256(geometry.encode()).hexdigest()


def parcel_rows(path):
    with sqlite3.connect(Path(path).absolute().as_uri() + "?mode=ro", uri=True) as db:
        for key, properties, geometry in db.execute("SELECT parcel_key,properties,geometry FROM parcels"):
            yield key, json.loads(properties), geometry


def coverage(properties):
    names = {properties.get("OWNERNAME"), properties.get("OWNER_SECONDARY"), properties.get("OWNER_ADDITIONAL")}
    names.discard(None)
    names.discard("")
    parties = set(properties.get("OWNER_PARTIES", []))
    return Counter(
        parcels=1, current_reported_owner=bool(names), historical_reported_owner=bool(properties.get("REPORTED_OWNERNAME")),
        reported_parties=bool(parties), multiple_reported_parties=len(parties | names) > 1,
        historical_only=bool(properties.get("REPORTED_OWNERNAME")) and not (names or parties),
        classified=bool(properties.get("ownership_class")),
        missing_names=not (names or parties or properties.get("REPORTED_OWNERNAME")),
    )


def build(base, output, county, name, attributes, report, metadata, revision=1):
    """Join dataset-specific matches to exact installed keys, tax lots and geometry."""
    root = Path(output) / f"{name.lower()}-ownership-enrichment"
    root.mkdir(parents=True, exist_ok=False, mode=0o700)
    before, after = Counter(), Counter()
    expected, applied = set(attributes), set()
    with sqlite3.connect(root / "owners.sqlite") as db:
        db.executescript(f"""
            PRAGMA application_id={APPLICATION_ID};
            PRAGMA user_version=3;
            CREATE TABLE enrichment(
                parcel_key TEXT PRIMARY KEY, taxlot TEXT NOT NULL, geometry_sha256 TEXT NOT NULL,
                attributes TEXT NOT NULL
            ) WITHOUT ROWID;
        """)
        with sqlite3.connect(Path(base).absolute().as_uri() + "?mode=ro", uri=True) as parcels:
            bbox = parcels.execute("SELECT min(west),min(south),max(east),max(north) FROM parcel_bounds").fetchone()
        for key, props, geometry in parcel_rows(base):
            if key.split(":", 1)[0] != county:
                raise ValueError("Base parcel county mismatch")
            before.update(coverage(props))
            if key in expected:
                update = attributes[key]
                validate_attributes(update)
                payload = json.dumps(update, ensure_ascii=False, separators=(",", ":"))
                if len(payload) > 131072:
                    raise ValueError("Ownership attributes exceed the lookup budget")
                db.execute("INSERT INTO enrichment VALUES (?,?,?,?)",
                           (key, str(props.get("TAXLOT") or "").strip(), geometry_hash(geometry), payload))
                props.update(update)
                applied.add(key)
            after.update(coverage(props))
        if applied != expected or not applied:
            raise ValueError("Ownership associations do not match the base")
        if db.execute("PRAGMA integrity_check").fetchone()[0] != "ok":
            raise ValueError("Enrichment database failed integrity check")
    report.update(before=dict(before), after=dict(after), enriched_parcels=len(applied))
    (root / "owner-validation.json").write_text(json.dumps(report, indent=2, sort_keys=True) + "\n")
    (root / "source-metadata.json").write_text(json.dumps(metadata, indent=2, sort_keys=True) + "\n")
    return finish(root, {"id": root.name, "name": f"{name} ownership enrichment", "bbox": bbox, "revision": revision},
                  "owners", county=county, owner_schema="oregon-owners-v3",
                  identity_strategy="installed-parcel-key-taxlot-geometry-v1", source_namespace=root.name,
                  parcel_count=before["parcels"], owner_count=len(applied), source_label=metadata["label"],
                  attribution=f'{metadata["label"]}. Source: {metadata["url"]}.',
                  source_updated_at=metadata.get("source_updated_at"))

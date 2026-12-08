"""Audit installed county and agency archives using the same Java resolver as Android."""
import argparse
import base64
from collections import Counter
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import datetime, timezone
from functools import lru_cache
import hashlib
import json
from pathlib import Path
import re
import shutil
import sqlite3
import subprocess
from tempfile import TemporaryDirectory

from zipfile import ZipFile

from shapely import STRtree, from_geojson

from . import baseline
from .enrichment import geometry_hash, validate_attributes

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "android/app/src/main"
RULES = APP / "assets/ownership-rules.tsv"
JAVA = APP / "java/org/oregonlandexplorer/ownership/Resolver.java"
LAYERS = {"oregon-parks", "oregon-state-land-inventory", "oregon-blm", "oregon-blm-fee",
          "oregon-usfs", "oregon-odf-management"}
ODF_SOURCE = "https://services1.arcgis.com/CD5mKowwN6nIaqd8/arcgis/rest/services/library_bnd_or_land_management_2026/FeatureServer/0"
DSL_SOURCE = "https://maps.dsl.state.or.us/arcgis/rest/services/SlisPublic/FeatureServer/0"


@dataclass(frozen=True)
class Claim:
    name: str = ""
    role: str = "TITLE"
    classification: str = ""


@dataclass
class Record:
    key: str
    dataset: str
    geometry: object
    title: Claim
    history: Claim = Claim(role="HISTORICAL")
    agency: Claim = Claim(role="UNKNOWN")
    site: str = ""
    old_kind: str = "unknown"
    additional_owner_names: tuple[str, ...] = ()
    untyped_party_names: tuple[str, ...] = ()


def value(fields, field):
    raw = fields.get(field)
    return "" if raw is None else str(raw).strip()


class Bridge:
    def __init__(self, java):
        self.java = java
        self.margin = float(java.stdout.readline())

    def request(self, *fields):
        self.java.stdin.write("\t".join(fields) + "\n")
        self.java.stdin.flush()
        answer = self.java.stdout.readline()
        if not answer:
            raise RuntimeError("Ownership resolver ended before the audit completed")
        return tuple(answer.rstrip("\n").split("\t"))

    @staticmethod
    def fields(claim):
        return [base64.b64encode(claim.name.encode()).decode(), claim.role, claim.classification]

    @lru_cache(maxsize=8192)
    def identify(self, claim):
        return self.request("inventory", *self.fields(claim))

    @lru_cache(maxsize=16384)
    def compare(self, a, b, interior):
        return self.request("interior" if interior else "edge", *self.fields(a), *self.fields(b))


@contextmanager
def resolver(rules):
    with TemporaryDirectory(prefix="ole-resolver-") as temp:
        subprocess.run(["javac", "-d", temp, str(JAVA), str(Path(__file__).with_name("AuditBridge.java"))], check=True)
        with subprocess.Popen(["java", "-Xmx384m", "-cp", temp, "AuditBridge", str(rules)],
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, encoding="utf-8") as process:
            try:
                yield Bridge(process)
            finally:
                process.stdin.close()
                process.wait()


def collect(paths, directory):
    """Copy only existing SQLite/GeoJSON payloads to a temporary read-only audit workspace."""
    packages = {}
    for path in paths:
        with ZipFile(path) as archive:
            if "manifest.json" in archive.namelist():
                ingest(archive, packages, directory)
                continue
            entries = [name for name in archive.namelist() if name.endswith(".olepack")]
            if not entries:
                raise ValueError(f"No map packages in {path.name}")
            for entry in entries:
                with archive.open(entry) as member, ZipFile(member) as package:
                    ingest(package, packages, directory)
    return packages


def ingest(archive, packages, directory):
    manifest = json.loads(archive.read("manifest.json"))
    kind = manifest.get("kind", "legacy")
    if kind not in {"parcels", "public-land", "owners", "legacy"}:
        return
    key = manifest["id"]
    if not re.fullmatch(r"[a-z][a-z0-9-]{0,63}", key):
        raise ValueError("Invalid package identifier")
    if key in packages:
        if manifest != packages[key][0]:
            raise ValueError(f"Conflicting revisions: {key}")
        return
    names = archive.namelist()
    name = "owners.sqlite" if kind == "owners" else (
        "parcels.sqlite" if "parcels.sqlite" in names else "parcels.geojson")
    path = directory / (key + "-" + name)
    with archive.open(name) as source, path.open("wb") as target:
        shutil.copyfileobj(source, target)
    expected = manifest.get("sha256", {}).get(name)
    if expected:
        with path.open("rb") as payload_file:
            if hashlib.file_digest(payload_file, "sha256").hexdigest() != expected:
                raise ValueError(f"Payload checksum mismatch: {key}")
    packages[key] = manifest, path


def payload(path):
    if path.suffix == ".geojson":
        with path.open() as source:
            for feature in json.load(source)["features"]:
                props = feature["properties"]
                yield "41047:" + str(props["OBJECTID"]), props, json.dumps(feature["geometry"], separators=(",", ":"))
        return
    with sqlite3.connect(path.as_uri() + "?mode=ro", uri=True) as db:
        for key, props, geometry in db.execute("SELECT parcel_key, properties, geometry FROM parcels"):
            yield key, json.loads(props), geometry


def overlay_records(packages):
    rows = {}
    for manifest, path in packages.values():
        if manifest.get("kind") != "owners":
            continue
        with sqlite3.connect(path.as_uri() + "?mode=ro", uri=True) as db:
            if manifest["owner_schema"] == "oregon-owners-v3":
                for key, lot, digest, raw in db.execute("SELECT parcel_key,taxlot,geometry_sha256,attributes FROM enrichment"):
                    if key in rows:
                        raise ValueError("Audit expects one active enrichment per parcel")
                    attributes = json.loads(raw)
                    validate_attributes(attributes)
                    rows[key] = lot, digest, attributes
                continue
            observed = manifest["owner_schema"] == "oregon-owners-v2"
            date = "source_lastupdate" if observed else "owner_as_of"
            sql = f"SELECT county,taxlot,taxacct,geometry_sha256,status,owner,reported_owner,{date} FROM owners"
            for county, lot, account, digest, status, owner, historical, timestamp in db.execute(sql):
                key = county, lot, account
                if key in rows:
                    raise ValueError("Audit expects one active owner overlay per county")
                rows[key] = digest, status, owner or "", historical or "", timestamp, observed
    return rows


def instant(value):
    if not value:
        return None
    try:
        if re.fullmatch(r"[0-9]{13}", value):
            return datetime.fromtimestamp(int(value) / 1000, timezone.utc)
        return datetime.fromisoformat(value.replace("Z", "+00:00"))
    except (ValueError, OverflowError):
        return None


def parcel_record(key, source, props, geometry, overlays, counts):
    enriched = overlays.get(key)
    if enriched:
        lot, digest, attributes = enriched
        if lot == value(props, "TAXLOT") and digest == geometry_hash(geometry):
            overlays.pop(key)
            props = {**props, **attributes}
            counts["enrichment_matched"] += 1
        else:
            counts["enrichment_binding_mismatch"] += 1
    owner = value(props, "OWNERNAME")
    historic = value(props, "REPORTED_OWNERNAME")
    if key.startswith("41047:marion-open:"):
        linked = overlays.pop(("41047", value(props, "TAXLOT"), value(props, "TAXACCT")), None)
        if linked:
            digest, status, name, reported, snapshot, observed = linked
            updated = instant(value(props, "LASTUPDATE"))
            dated = instant(snapshot)
            if digest != hashlib.sha256(geometry.encode()).hexdigest():
                counts["overlay_geometry_mismatch"] += 1
            elif status == "matched" and (updated is not None or observed) and not (
                    updated and dated and updated > dated):
                owner = name
                counts["overlay_matched"] += 1
            elif status in {"matched", "stale", "parcel_changed"}:
                historic = reported
                counts["overlay_historical"] += 1
            else:
                counts["overlay_" + status] += 1
    classification = value(props, "ownership_class")
    parties = props.get("OWNER_PARTIES")
    if not isinstance(parties, list):
        parties = []
    names = [value(props, "OWNER_SECONDARY"), value(props, "OWNER_ADDITIONAL")]
    additional_names = tuple(dict.fromkeys(name for name in names if name and name != owner))
    return Record(key, source, from_geojson(geometry), Claim(owner, classification=classification),
                  Claim(historic, "HISTORICAL"), old_kind=baseline.kind(owner, classification),
                  additional_owner_names=additional_names, untyped_party_names=tuple(parties))


def land_record(key, manifest, fields, geometry):
    dataset, source, role = (manifest[k] for k in ("id", "parcel_source", "land_relation"))
    agency, site = value(fields, "agency"), value(fields, "site")
    fee = dataset == "oregon-odf-management" and source == ODF_SOURCE and role == "management"
    name = value(fields, "fee_title_holder") if fee else agency if role == "surface-ownership" else ""
    if baseline.normalize(name) in {"not stateowned", "not state owned"}:
        name = ""
    policy_role = {"management": "MANAGEMENT", "owned-or-managed": "OWNED_OR_MANAGED",
                   "administrative": "ADMINISTRATIVE"}.get(role, "UNKNOWN")
    old_kind = baseline.kind(name, state_inventory=bool(name and dataset == "oregon-state-land-inventory" and source == DSL_SOURCE))
    return Record(key, dataset, from_geojson(geometry), Claim(name),
                  agency=Claim(agency, policy_role), site=site, old_kind=old_kind)


def spatial_scope(a, b, margin):
    intersection = a.intersection(b)
    if intersection.area <= 0:
        return None
    # Convert the 2 m Android interior guard to angular units independently on each axis.
    from math import cos, radians
    points = intersection.geoms if intersection.geom_type.startswith("Multi") or intersection.geom_type == "GeometryCollection" else [intersection]
    for piece in points:
        if piece.area <= 0:
            continue
        point = piece.representative_point()
        lon_scale = 111320 * cos(radians(point.y))
        if piece.boundary.distance(point) * lon_scale > margin:
            return True
        # The conservative fallback still finds wide east-west/narrow north-south overlaps.
        from shapely.affinity import scale
        if scale(piece, xfact=lon_scale, yfact=111320, origin=point).boundary.distance(point) > margin:
            return True
    return False


class Report:
    def __init__(self, bridge, private):
        self.bridge = bridge
        self.private = private
        self.names = Counter()
        self.identities = set()
        self.counts = Counter()
        self.by_source = {}
        self.patterns = {}
        self.transitions = Counter()
        self.review = []

    def inventory(self, record):
        counts = self.by_source.setdefault(record.dataset, Counter())
        counts["rows"] += 1
        self.counts["spatial_records"] += 1
        claims = [
            ("", record.title), ("", record.history), ("", record.agency),
            ("", Claim(record.site, "ADMINISTRATIVE")),
            *(("CO_REPORTED_OWNER", Claim(name, "UNKNOWN")) for name in record.additional_owner_names),
            *(("REPORTED_PARTY", Claim(name, "UNKNOWN")) for name in record.untyped_party_names),
        ]
        for role_label, claim in claims:
            if not claim.name and claim.role != "TITLE":
                continue
            identity, category, kind = self.bridge.identify(claim)
            role = role_label or claim.role
            counts[f"{role}:{category}:{kind}"] += 1
            self.counts[f"inventory_{category}"] += 1
            if category == "missing":
                continue
            self.names[(role, claim.name, category, kind, identity)] += 1
            if identity:
                self.identities.add(identity)
            if claim.role == "TITLE" and kind.lower() != record.old_kind:
                counts[f"classification_{record.old_kind}_to_{kind.lower()}"] += 1

    def pair(self, left, right, interior, assessor=False):
        self.counts["spatial_pairs"] += 1
        if not interior:
            self.counts["boundary_scope_pairs"] += 1
        first, second = left.title, right.title
        old = baseline.conflicts(first.name if baseline.usable(first.name) else None,
                                 second.name if baseline.usable(second.name) else None,
                                 left.old_kind, right.old_kind, assessor)
        status, reason = self.bridge.compare(first, second, interior)
        if old:
            self.counts["v094_conflict_pairs"] += 1
        self.transitions[f"{'conflict' if old else 'no-conflict'}:{status}:{reason}"] += 1
        if status == "CONTRADICTION":
            self.counts["remaining_title_contradictions"] += 1
        if old and status in {"CONSISTENT", "NAMING", "COMPATIBLE"}:
            self.counts["equivalent_false_conflicts_resolved"] += 1
        if old and status == "INSUFFICIENT":
            self.counts["baseline_conflicts_requiring_information"] += 1
        if not old and status == "CONTRADICTION":
            self.counts["new_title_contradictions"] += 1
        for title, role in [(first, right.agency), (second, left.agency), (left.history, second)]:
            if role.name and title.name and role.role != "UNKNOWN":
                secondary, _ = self.bridge.compare(title, role, interior)
                self.counts[f"role_comparison_{secondary.lower()}"] += 1
        if old or status == "CONTRADICTION":
            pattern = f"{left.dataset}|{right.dataset}|{reason}"
            self.patterns[pattern] = self.patterns.get(pattern, 0) + 1
            if self.private and status in {"CONTRADICTION", "INSUFFICIENT"}:
                self.review.append([left.dataset, left.key, first.name, right.dataset, right.key, second.name,
                                    left.old_kind, right.old_kind, interior, status, reason])


def verify_release_rules(bridge):
    cases = [
        (Claim("CITY OF ENTERPRISE"), Claim("ENTERPRISE CITY OF"), True, ("NAMING", "SAME_CANONICAL_ENTITY")),
        (Claim("United States"), Claim("National Park Service"), True, ("COMPATIBLE", "PRINCIPAL_AND_AGENCY")),
        (Claim("OREGON STATE OF"), Claim("US GOVERNMENT"), True, ("CONTRADICTION", "DIFFERENT_PRINCIPALS")),
        (Claim("United States"), Claim("ODF", "MANAGEMENT"), True, ("INSUFFICIENT", "NO_COMPARABLE_TITLE")),
        (Claim("OREGON STATE OF"), Claim("US GOVERNMENT"), False, ("INSUFFICIENT", "BOUNDARY_SCOPE")),
    ]
    for first, second, interior, expected in cases:
        if bridge.compare(first, second, interior) != expected:
            raise ValueError("Ownership configuration failed the county release checks")


def audit(archives, output, rules=RULES, review=None, required_counties=(), *, compare_statewide_pairs=True):
    with TemporaryDirectory(prefix="ole-ownership-audit-") as directory, resolver(rules) as bridge:
        verify_release_rules(bridge)
        packages = collect(archives, Path(directory))
        if not LAYERS.issubset(packages):
            raise ValueError(f"Missing statewide layers: {', '.join(sorted(LAYERS - packages.keys()))}")
        report = Report(bridge, review is not None)
        overlays = overlay_records(packages)
        report.counts["owner_overlay_source_rows"] = len(overlays)
        land = []
        for manifest, path in packages.values():
            if manifest.get("kind") == "public-land":
                for key, props, geometry in payload(path):
                    record = land_record(key, manifest, props, geometry)
                    report.inventory(record)
                    land.append(record)
        tree = STRtree([r.geometry for r in land])
        if compare_statewide_pairs:
            for index, record in enumerate(land):
                for other in tree.query(record.geometry, predicate="intersects"):
                    if other <= index:
                        continue
                    scope = spatial_scope(record.geometry, land[other].geometry, bridge.margin)
                    if scope is not None:
                        report.pair(record, land[other], scope)
        found = set()
        for manifest, path in packages.values():
            if manifest.get("kind", "legacy") not in {"parcels", "legacy"}:
                continue
            found.add(manifest.get("county", "41047"))
            for key, props, geometry in payload(path):
                record = parcel_record(key, manifest["id"], props, geometry, overlays, report.counts)
                report.inventory(record)
                for other in tree.query(record.geometry, predicate="intersects"):
                    scope = spatial_scope(record.geometry, land[other].geometry, bridge.margin)
                    if scope is not None:
                        report.pair(record, land[other], scope, assessor=True)
        if not found or not set(required_counties).issubset(found):
            raise ValueError("Missing required assessor packages: " + ", ".join(sorted(set(required_counties) - found)))
        report.counts["unlinked_owner_overlay_rows"] = len(overlays)
        report.counts["distinct_raw_names"] = len({row[1] for row in report.names})
        report.counts["distinct_resolved_identities"] = len(report.identities)
        report.counts["distinct_unresolved_names"] = len({row[1] for row in report.names if not row[4]})
        result = {"baseline": "08e490221367184a308ff0e6ab5366d67641f10f",
                  "rules_sha256": hashlib.sha256(rules.read_bytes()).hexdigest(),
                  "counties": sorted(found), "statewide_layers": sorted(LAYERS),
                  "statewide_pairs_included": compare_statewide_pairs,
                  "counts": dict(report.counts), "by_source": report.by_source, "transitions": report.transitions,
                  "review_categories": report.patterns}
        output.parent.mkdir(parents=True, exist_ok=True)
        output.write_text(json.dumps(result, indent=2, sort_keys=True) + "\n")
        if review:
            review.parent.mkdir(parents=True, exist_ok=True)
            with review.open("w", encoding="utf-8") as private:
                for row, count in sorted(report.names.items()):
                    private.write(json.dumps({"inventory": row, "count": count}, ensure_ascii=False) + "\n")
                for row in report.review:
                    private.write(json.dumps({"review": row}, ensure_ascii=False) + "\n")
        return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--review", type=Path, help="Private JSONL including original names and source IDs")
    parser.add_argument("--rules", type=Path, default=RULES)
    parser.add_argument("--county", action="append", default=[])
    parser.add_argument("--county-comparisons-only", action="store_true",
                        help="Reuse the statewide inventories and compare only the submitted assessor polygons")
    parser.add_argument("archives", type=Path, nargs="+")
    args = parser.parse_args()
    audit(args.archives, args.output, args.rules, args.review, args.county,
          compare_statewide_pairs=not args.county_comparisons_only)


if __name__ == "__main__":
    main()

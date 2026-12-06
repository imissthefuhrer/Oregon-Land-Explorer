"""Read the county's published Polk shapefile and active assessor roll."""
from collections import Counter, defaultdict
from datetime import datetime, timezone
import csv
import hashlib
from io import TextIOWrapper
import os
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.request import urlretrieve
from zipfile import ZipFile

from pyogrio.raw import read
from pyproj import Transformer
from shapely import from_wkb
from shapely.geometry import mapping, shape
from shapely.ops import transform
from shapely.prepared import prep

from .county import digest, repair
from .ownership.audit import value
from .parcels import fingerprint


def lot(value):
    return value.strip().lstrip("0") or "0"


def extract(config, boundary):
    with TemporaryDirectory(prefix="ole-polk-") as stage:
        inputs = Path(os.environ.get("OLE_POLK_BULK_DIR", stage)).resolve()
        geometry, roll = inputs / "boundaries.zip", inputs / "owners.zip"
        for path, url in [(geometry, config["url"]), (roll, config["roll_url"])]:
            if not path.exists():
                urlretrieve(url, path)
        return read_county(config, boundary, geometry, roll)


def archive_date(path, member):
    with ZipFile(path) as archive:
        return datetime(*archive.getinfo(member).date_time).date().isoformat()


def read_county(config, boundary, geometry, roll):
    member = "shapefiles/txltprp27.shp"
    table = "output/REAL_ACCOUNT.csv"
    geometry_date, roll_date = archive_date(geometry, member), archive_date(roll, table)
    selected = list(config["fields"].values()) + ["TAXLOT", "OwnerLine1"]
    metadata, ids, shapes, arrays = read(f"zip://{geometry}!{member}", columns=selected, return_fids=True)
    project = Transformer.from_crs(metadata["crs"], "EPSG:4326", always_xy=True)
    rows = defaultdict(list)
    with ZipFile(roll) as archive, archive.open(table) as source:
        for row in csv.DictReader(TextIOWrapper(source, encoding="cp1252")):
            if row["ACCOUNT_STATUS"] == "A":
                rows[row["ACCOUNT_ID"].strip()].append(row)
    tallies = Counter()
    features, hashes, missing = [], {}, []
    county = prep(boundary.buffer(.001))
    for fid, encoded, values in zip(ids, shapes, zip(*arrays)):
        if encoded is None:
            missing.append(int(fid))
            continue
        source = dict(zip(metadata["fields"], values))
        props = {"OBJECTID": int(fid)}
        props.update({key: value(source, field) for key, field in config["fields"].items()})
        if not props["ACRES"]:
            props["ACRES"] = None
        elif props["ACRES"]:
            props["ACRES"] = float(props["ACRES"])
        earlier = value(source, "OwnerLine1")
        accounts = rows.get(props["TAXACCT"], [])
        direct = (len(accounts) == 1 and value(accounts[0], "TAXLOT") and value(source, "TAXLOT") and
                  lot(value(accounts[0], "TAXLOT")) == lot(value(source, "TAXLOT")))
        if direct:
            name = value(accounts[0], "OWNER_1")
            if name:
                props.update(OWNERNAME=name, owner_source=config["roll_url"],
                    owner_data_status=f"Polk County assessment roll published {roll_date}. Active account and tax lot match.")
                tallies["active_roll_matches"] += 1
                if earlier and earlier.casefold() != name.casefold():
                    props.update(REPORTED_OWNERNAME=earlier,
                        historical_owner_source=f"Polk County GIS parcel archive published {geometry_date}.")
                    tallies["historical_owner_matches"] += 1
        if earlier and "OWNERNAME" not in props:
            props.update(REPORTED_OWNERNAME=earlier,
                historical_owner_source=f"Polk County GIS parcel archive published {geometry_date}.",
                owner_data_status="Historical GIS owner. Current roll did not have an unambiguous account and tax-lot match.")
            tallies["historical_owner_matches"] += 1
        feature = {"type": "Feature", "id": int(fid), "properties": props,
                   "geometry": mapping(transform(project.transform, from_wkb(encoded)))}
        polygon, audit = repair(feature)
        if not county.intersects(polygon):
            raise ValueError(f"Polk parcel outside county reference: {fid}")
        features.append(feature)
        hashes[str(fid)] = audit
    if len(features) < config["minimum_records"] or len(features) + len(missing) != len(ids):
        raise ValueError("Polk shapefile inventory did not reconcile")
    def sha(path):
        with path.open("rb") as content:
            return hashlib.file_digest(content, "sha256").hexdigest()
    report = {
        "source": config["url"], "publisher": config["publisher"], "terms": config["terms"],
        "retrieved_at": datetime.now(timezone.utc).isoformat(), "source_editing_info": {},
        "geometry_publication": geometry_date, "owner_roll_publication": roll_date,
        "geometry_sha256": sha(geometry), "owner_roll_sha256": sha(roll), "owner_roll_source": config["roll_url"],
        "inventory_count": len(ids), "record_count": len(features), "nonspatial_source_rows": len(missing),
        "nonspatial_source_ids_sha256": digest(missing), "inventory_reconciled": True,
        "owner_count": tallies["active_roll_matches"], "historical_owner_matches": tallies["historical_owner_matches"],
        "repaired_polygons": sum(isinstance(record, dict) for record in hashes.values()),
    }
    return {"type": "FeatureCollection", "features": features}, hashes, report

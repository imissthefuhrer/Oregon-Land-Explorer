import json
import sqlite3
from zipfile import ZipFile

from pipeline.ownership.enrichment import build


def test_package_declares_source_attribution_for_android(tmp_path):
    base = tmp_path / "base.sqlite"
    key = "41005:clackamas-parcels:1"
    with sqlite3.connect(base) as db:
        db.execute("CREATE TABLE parcels(parcel_key, properties, geometry)")
        db.execute("INSERT INTO parcels VALUES (?, ?, ?)", (key, '{"TAXLOT":"11E010000100"}', '{}'))
        db.execute("CREATE TABLE parcel_bounds(west, south, east, north)")
        db.execute("INSERT INTO parcel_bounds VALUES (-123, 45, -122, 46)")
    url = "https://example.test/assessor"
    build(base, tmp_path, "41005", "Clackamas", {key: {"OWNERNAME": "TEST OWNER"}}, {},
          {"url": url, "label": "Test assessor records"})
    with ZipFile(tmp_path / "clackamas-ownership-enrichment.olepack") as z:
        manifest = json.loads(z.read("manifest.json"))
        assert url in manifest["attribution"]
        assert manifest["owner_count"] == 1

"""Generate exact offline tap fixtures without exporting owner names."""
import argparse
import hashlib
import json
import sqlite3
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from shapely.geometry import Point, shape

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('parcels', type=Path)
parser.add_argument('output', type=Path)
parser.add_argument('county', choices=['lincoln', 'tillamook', 'clatsop'])
args = parser.parse_args()
targets = {
    'lincoln': [('Lincoln City', -124.013, 44.967), ('Newport', -124.054, 44.638), ('Eddyville', -123.767, 44.635)],
    'tillamook': [('Bayocean Peninsula', -123.954, 45.529), ('Tillamook State Forest', -123.562, 45.588)],
    'clatsop': [('Fort Stevens', -123.964, 46.204), ('Astoria', -123.824, 46.187)],
}
with TemporaryDirectory() as temporary, ZipFile(args.parcels) as package:
    manifest = json.loads(package.read('manifest.json'))
    database = package.extract('parcels.sqlite', temporary)
    with sqlite3.connect(database) as db:
        cases = []
        for label, lon, lat in targets[args.county]:
            point = Point(lon, lat)
            radius = .025
            candidates = []
            for key, owner, geometry in db.execute(
                'SELECT p.parcel_key,p.owner,p.geometry FROM parcels p JOIN parcel_bounds b USING(id) '
                'WHERE west<=? AND east>=? AND south<=? AND north>=?',
                (lon + radius, lon - radius, lat + radius, lat - radius),
            ):
                polygon = shape(json.loads(geometry))
                if polygon.distance(point) < radius:
                    candidates.append((polygon.distance(point), key, owner, polygon))
            _, key, owner, polygon = min(candidates, key=lambda row: row[:2])
            interior = polygon.representative_point()
            cases.append({'label': label, 'key': key, 'lon': interior.x, 'lat': interior.y,
                          'owner_sha256': hashlib.sha256(owner.encode()).hexdigest() if owner else None})
    args.output.write_text(json.dumps({'id': manifest['id'], 'parcel_count': manifest['parcel_count'],
                                      'owner_count': manifest['owner_count'], 'cases': cases}))

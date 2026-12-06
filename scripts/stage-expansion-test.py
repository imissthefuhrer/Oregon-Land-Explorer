"""Build name-free Android selection expectations from already validated parcels."""
import argparse
from contextlib import closing
import hashlib
import json
from pathlib import Path
import shutil
import sqlite3
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from shapely import from_geojson
from shapely.geometry import Point

TARGETS = {
    '41053': [(-123.311, 44.921), (-123.519, 44.938)],
    '41071': [(-123.203, 45.210), (-123.413, 45.267)],
    '41067': [(-123.111, 45.557), (-123.303, 45.642)],
    '41043': [(-122.912, 44.535), (-122.497, 44.483)],
    '41003': [(-123.310, 44.594), (-123.528, 44.585)],
}
# Near-border field points. Actual test locations come from the exact source polygons.
BORDERS = {
    '41053': (-123.131, 45.072), '41071': (-123.134, 45.087),
    '41067': (-123.070, 45.371), '41043': (-123.105, 44.637), '41003': (-123.115, 44.626),
}


def expectations(county, archives):
    targets = [*TARGETS[county], BORDERS[county]]
    closest = [(float('inf'), None) for _ in targets]
    with TemporaryDirectory(prefix='ole-phone-test-') as stage:
        for file in archives:
            with ZipFile(file) as archive:
                manifest = json.loads(archive.read('manifest.json'))
                with archive.open('parcels.sqlite') as source, (Path(stage) / 'parcels.sqlite').open('wb') as dest:
                    shutil.copyfileobj(source, dest)
            with closing(sqlite3.connect(str(Path(stage) / 'parcels.sqlite'))) as db:
                for key, props, boundary in db.execute('SELECT parcel_key, properties, geometry FROM parcels'):
                    fields = json.loads(props)
                    geometry = from_geojson(boundary)
                    point = geometry.representative_point()
                    name = fields.get('OWNERNAME') or fields.get('REPORTED_OWNERNAME')
                    for i, target in enumerate(targets):
                        if i == 0 and manifest['owner_count'] and not fields.get('OWNERNAME'):
                            continue
                        distance = point.distance(Point(target))
                        if distance >= closest[i][0]:
                            continue
                        closest[i] = distance, dict(
                            key=key, longitude=point.x, latitude=point.y, historical=bool(name and not fields.get('OWNERNAME')),
                            owner_sha256=hashlib.sha256(name.strip().encode()).hexdigest() if name else None)
    if any(point is None for _, point in closest):
        raise ValueError(f'No offline test points for {county}')
    return {'county': county, 'points': [point for _, point in closest]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('county', choices=TARGETS)
    parser.add_argument('output', type=Path)
    parser.add_argument('parcels', type=Path, nargs='+')
    args = parser.parse_args()
    args.output.write_text(json.dumps(expectations(args.county, args.parcels), indent=2) + '\n')


if __name__ == '__main__':
    main()

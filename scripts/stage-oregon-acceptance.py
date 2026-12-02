"""Choose interior and inholding test points from exact production polygons."""
import json
import sqlite3
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile

from shapely.geometry import Point, Polygon, shape

ROOT = Path('output/install')
FIXTURES = Path('output/fixtures')


def features(package, box):
    with TemporaryDirectory() as tmp:
        with ZipFile(ROOT / (package + '.olepack')) as archive:
            file = archive.extract('parcels.sqlite', tmp)
        with sqlite3.connect(file) as db:
            for properties, geometry in db.execute(
                'SELECT properties, geometry FROM parcels p JOIN parcel_bounds b USING(id) '
                'WHERE b.west <= ? AND b.east >= ? AND b.south <= ? AND b.north >= ?', box
            ):
                yield json.loads(properties), shape(json.loads(geometry))


def nearest(package, lon, lat, radius):
    point = Point(lon, lat)
    area = (lon + radius, lon - radius, lat + radius, lat - radius)
    rows = [(geom.distance(point), geom.area, props, geom) for props, geom in features(package, area)]
    if not rows:
        raise ValueError(f'No {package} polygon near {point}')
    _, _, props, geom = min(rows, key=lambda row: row[:2])
    interior = geom.intersection(point.buffer(radius)).representative_point()
    if interior.is_empty or not geom.contains(interior):
        raise ValueError(f'No interior test point for {package}')
    return props, interior


def stage_update_fixtures():
    FIXTURES.mkdir(exist_ok=True)
    with ZipFile(ROOT / 'oregon-parks.olepack') as source:
        manifest = json.loads(source.read('manifest.json'))
        manifest['revision'] += 1
        for name, corrupt in [('parks-update.olepack', False), ('parks-invalid.olepack', True)]:
            copy = {**manifest, 'sha256': dict(manifest['sha256'])}
            if corrupt:
                copy['sha256']['parcels.sqlite'] = '0' * 64
            with ZipFile(FIXTURES / name, 'w', compression=ZIP_DEFLATED) as dest:
                dest.writestr('manifest.json', json.dumps(copy))
                for entry in source.namelist():
                    if entry != 'manifest.json':
                        dest.writestr(entry, source.read(entry))


def largest_clackamas():
    with TemporaryDirectory() as tmp:
        with ZipFile(ROOT / 'clackamas-parcels.olepack') as archive:
            database = archive.extract('parcels.sqlite', tmp)
        with sqlite3.connect(database) as db:
            # Scan lengths without sorting geometry texts into a temporary SQLite table.
            length, row = max(db.execute('SELECT length(CAST(geometry AS BLOB)), id FROM parcels'))
            key, geometry = db.execute('SELECT parcel_key, geometry FROM parcels WHERE id = ?', (row,)).fetchone()
    point = shape(json.loads(geometry)).representative_point()
    return {'key': key, 'lat': point.y, 'lon': point.x, 'bytes': length}


def main():
    cases = []
    for package, label, lon, lat, radius in [
        ('clackamas-parcels', 'Oregon City', -122.607, 45.353, .006),
        ('clackamas-parcels', 'Clackamas forest', -122.055, 45.18, .05),
        ('oregon-parks', 'Milo McIver State Park', -122.36, 45.31, .03),
        ('oregon-blm', 'Sandy Ridge vicinity', -122.17, 45.39, .08),
        ('oregon-blm-fee', 'Steens Mountain fee ownership', -118.58, 42.68, .15),
        ('oregon-state-land-inventory', 'Milo McIver State Park state ownership', -122.36, 45.31, .04),
        ('oregon-odf-management', 'Clackamas land management', -122.36, 45.31, .08),
        ('oregon-usfs', 'Mount Hood National Forest', -121.78, 45.28, .05),
    ]:
        props, point = nearest(package, lon, lat, radius)
        cases.append({'package': package, 'label': label, 'object_id': props['OBJECTID'],
                      'lat': point.y, 'lon': point.x, 'agency': props.get('agency')})

    # Interior rings are source-defined USFS gaps. Their ownership remains unknown.
    envelope = (-121.65, -122.12, 45.41, 45.12)
    surrounding = [geom for _, geom in features('oregon-usfs', envelope)]
    for outer in surrounding:
        components = outer.geoms if outer.geom_type == 'MultiPolygon' else [outer]
        for part in components:
            for ring in part.interiors:
                point = Polygon(ring).representative_point()
                if (envelope[1] < point.x < envelope[0] and envelope[3] < point.y < envelope[2]
                        and not any(geom.covers(point) for geom in surrounding)):
                    cases.append({'package': 'oregon-usfs', 'label': 'USFS surface-ownership gap',
                                  'lat': point.y, 'lon': point.x, 'absent': True})
                    break
            if cases[-1].get('absent'):
                break
        if cases[-1].get('absent'):
            break
    if not cases[-1].get('absent'):
        raise ValueError('No USFS polygon hole found for inholding coverage test')
    (ROOT / 'acceptance-points.json').write_text(json.dumps(cases, indent=2))
    stage_update_fixtures()
    (FIXTURES / 'largest-clackamas.json').write_text(json.dumps(largest_clackamas()))


if __name__ == '__main__':
    main()

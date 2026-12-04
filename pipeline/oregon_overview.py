"""Build the small bundled reference map without touching county or ownership packages."""
import argparse
import gzip
import json
from pathlib import Path
from zipfile import ZipFile

import mapbox_vector_tile
from pmtiles.reader import MmapSource, Reader, all_tiles
from shapely import coverage_is_valid, coverage_simplify, make_valid, set_precision
from shapely.geometry import Point, mapping, shape
from shapely.ops import unary_union

from .build_corridor import run
from .county import request, write
from .oregon_layers import CONFIG, OREGON_ENVELOPE
from .packages import sha

OSM = 'https://download.geofabrik.de/north-america/us/oregon-latest.osm.pbf'
COAST = 'https://osmdata.openstreetmap.de/download/water-polygons-split-4326.zip'
COAST_ENVELOPE = (-132, 40, -122, 48)
ASSETS = Path('android/app/src/main/assets/overview')
WORK = Path('work/oregon-overview')
LIMIT = 5 * 1024 * 1024

# Offshore control points and nearby fixed land sites. The bay and lake polygons
# are also exercised in Android alongside the installed regional water layers.
COAST_SAMPLES = {
    'Lincoln City': ((-124.040, 44.974), (-124.008, 44.974)),
    'Bayocean': ((-123.975, 45.526), (-123.955, 45.526)),
    'Tillamook Bay': ((-124.005, 45.559), (-123.890, 45.457)),
    'Fort Stevens': ((-124.037, 46.180), (-123.969, 46.176)),
}


def download(url, dest):
    if not dest.exists():
        partial = dest.with_suffix('.download')
        run('curl', '-4', '--fail', '--location', '--retry', '4', '--retry-all-errors',
            '--connect-timeout', '30', '--max-time', '900', '--output', partial, url)
        partial.replace(dest)
    return dest


def feature(geometry, **properties):
    return {'type': 'Feature', 'geometry': mapping(geometry), 'properties': properties}


def write_features(path, features):
    path.write_text(json.dumps({'type': 'FeatureCollection', 'features': features},
                               ensure_ascii=False, separators=(',', ':')) + '\n')


def build_coast(archive, output):
    west, south, east, north = map(str, COAST_ENVELOPE)
    clipped = WORK / 'water-clipped.geojson'
    coast_dir = 'water-polygons-split-4326'
    with ZipFile(archive) as source:
        for extension in ('shp', 'shx', 'dbf', 'prj'):
            source.extract(f'{coast_dir}/water_polygons.{extension}', WORK)
    run('ogr2ogr', '-overwrite', '-f', 'GeoJSON', '-spat', west, south, east, north,
        '-clipsrc', 'spat_extent', clipped, WORK / coast_dir / 'water_polygons.shp')
    pieces = [make_valid(shape(item['geometry'])) for item in json.loads(clipped.read_text())['features']
              if item['geometry']]
    # The upstream ocean polygons overlap at boundaries. Dissolve those overlaps
    # before drawing a single continuous fill, and cap precision at about a metre.
    ocean = set_precision(unary_union(pieces).simplify(0.000015, preserve_topology=True), 0.00001)
    if ocean.is_empty or not ocean.is_valid or ocean.geom_type not in ('Polygon', 'MultiPolygon'):
        raise ValueError('Expected valid Oregon Pacific Ocean polygon geometry')
    for name, (wet, dry) in COAST_SAMPLES.items():
        if not ocean.contains(Point(wet)) or ocean.covers(Point(dry)):
            raise ValueError(f'Coastline control point failed at {name}')
    write_features(output, [feature(ocean)])
    return ocean


def build_counties(ocean, output):
    config = json.loads(CONFIG.read_text())
    name_field = config['county_boundary_field']
    response = request(config['county_boundary'] + '/query', where='fips_code BETWEEN 41001 AND 41071',
                       outFields=f'{name_field},fips_code', outSR=4326, returnGeometry='true', f='geojson')
    rows = sorted(response['features'], key=lambda item: int(item['properties']['fips_code']))
    if [int(item['properties']['fips_code']) for item in rows] != list(range(41001, 41072, 2)):
        raise ValueError('Expected all 36 distinct Oregon counties')
    land = [make_valid(shape(item['geometry'])).difference(ocean) for item in rows]
    # Preserve shared edges when the provider publishes them as a valid coverage.
    if coverage_is_valid(land):
        simplified = coverage_simplify(land, 0.003)
    else:
        simplified = [geom.simplify(0.001, preserve_topology=True) for geom in land]
    features = []
    for item, geom in zip(rows, simplified, strict=True):
        if geom.is_empty or not geom.is_valid:
            raise ValueError('Invalid county land geometry')
        props = item['properties']
        name = props[name_field].strip().title().removesuffix(' County')
        fips = str(int(props['fips_code']))
        geom = set_precision(geom, 0.00001)
        features.extend([feature(geom, fips=fips), feature(geom.representative_point(), fips=fips, name=name)])
    write_features(output, features)


def build_overview(osm, output):
    bounds = list(OREGON_ENVELOPE)
    config = {
        'layers': {name: {'minzoom': 4, 'maxzoom': 9} for name in ('roads', 'water', 'waterway', 'place')},
        'settings': {'minzoom': 4, 'maxzoom': 9, 'basezoom': 9, 'bounding_box': bounds,
                     'include_ids': False, 'name': 'Oregon overview', 'version': '1',
                     'compress': 'gzip', 'description': 'Oregon highways, waterways, and towns'}
    }
    config['layers']['water'].update(filter_below=9, filter_area=0.0002)
    for layer in ('roads', 'waterway', 'water'):
        config['layers'][layer].update(simplify_below=10, simplify_level=0.0003)
    write(WORK / 'tilemaker.json', config)
    output.unlink(missing_ok=True)
    run('tilemaker', '--input', osm, '--output', output, '--config', WORK / 'tilemaker.json',
        '--process', 'pipeline/vector/overview.lua', '--bbox', ','.join(map(str, bounds)))
    layers, cities = set(), set()
    with output.open('rb') as stream:
        source = MmapSource(stream)
        header = Reader(source).header()
        if (header['min_zoom'], header['max_zoom']) != (4, 9):
            raise ValueError('Unexpected Oregon overview zoom range')
        for (zoom, _, _), blob in all_tiles(source):
            if zoom != 4:
                continue
            tile = mapbox_vector_tile.decode(gzip.decompress(blob))
            layers.update(tile)
            cities.update(feat['properties']['name'] for feat in tile.get('place', {}).get('features', []))
    if not {'roads', 'water', 'waterway', 'place'} <= layers or not {'Portland', 'Salem', 'Eugene', 'Bend'} <= cities:
        raise ValueError(f'Overview is missing statewide map features: {layers}, {cities}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--osm', type=Path, help='Reuse the Oregon bulk PBF from a prior GIS build')
    parser.add_argument('--coast', type=Path, help='Reuse a processed WGS84 ocean polygons ZIP')
    args = parser.parse_args()
    WORK.mkdir(parents=True, exist_ok=True)
    ASSETS.mkdir(parents=True, exist_ok=True)
    osm = args.osm or download(OSM, WORK / 'oregon.osm.pbf')
    coast = args.coast or download(COAST, WORK / 'water-polygons-split-4326.zip')
    ocean = build_coast(coast, ASSETS / 'pacific.geojson')
    build_counties(ocean, ASSETS / 'counties.geojson')
    build_overview(osm, ASSETS / 'overview.pmtiles')
    files = {p.name: p.stat().st_size for p in ASSETS.iterdir()}
    if sum(files.values()) > LIMIT:
        raise ValueError(f'Overview exceeds its 5 MiB data budget: {files}')
    Path('output').mkdir(exist_ok=True)
    write(Path('output/overview-validation.json'), {'files': files,
          'osm': {'source': OSM, 'sha256': sha(osm)}, 'coast': {'source': COAST, 'sha256': sha(coast)},
          'counties': json.loads(CONFIG.read_text())['county_boundary'],
          'validated_ocean_land_pairs': list(COAST_SAMPLES)})


if __name__ == '__main__':
    main()

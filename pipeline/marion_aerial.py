"""Build a county-clipped OSIP .olepack with the existing PMTiles and package writers."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from io import BytesIO
import json
import re
from pathlib import Path
import sqlite3
from tempfile import TemporaryDirectory

from PIL import Image, ImageDraw
from pmtiles.tile import Compression, TileType, zxy_to_tileid
from pmtiles.writer import Writer
from pyproj import Transformer
from shapely.geometry import box, mapping, shape
from shapely.ops import transform
from shapely.prepared import prep

from .http import fetch
from .imagery import SOURCE, tile_bounds, tile_xy
from .packages import finish

ATTRIBUTION = 'Oregon Statewide Imagery Program (OSIP), 2024 · Oregon Geospatial Enterprise Operations'
LOW_ZOOM = 8
HIGH_ZOOM = 17
TILE_SIZE = 256
BLOCK_SIZE = 16
STANDARD_PACKAGE_ID = 'marion-aerial'


def blocks(coverage, bounds, low, high):
    west, south, east, north = bounds
    region = prep(coverage)
    for z in range(high, low - 1, -1):
        left, top = tile_xy(west, north, z)
        right, bottom = tile_xy(east, south, z)
        for x in range(left, right + 1, BLOCK_SIZE):
            for y in range(top, bottom + 1, BLOCK_SIZE):
                cols = min(BLOCK_SIZE, right + 1 - x)
                rows = min(BLOCK_SIZE, bottom + 1 - y)
                xmin, _, _, ymax = tile_bounds(z, x, y)
                _, ymin, xmax, _ = tile_bounds(z, x + cols - 1, y + rows - 1)
                extent = (xmin, ymin, xmax, ymax)
                if region.intersects(box(*extent)):
                    yield (z, x, y, cols, rows, extent)


def mask_block(coverage, extent, width, height):
    if coverage.covers(box(*extent)):
        return None
    clip = coverage.intersection(box(*extent))
    xmin, ymin, xmax, ymax = extent
    mask = Image.new('L', (width, height))
    draw = ImageDraw.Draw(mask)

    def pixels(ring):
        return [((x - xmin) * width / (xmax - xmin), (ymax - y) * height / (ymax - ymin))
                for x, y in ring.coords]

    polygons = [clip] if clip.geom_type == 'Polygon' else getattr(clip, 'geoms', [])
    for polygon in polygons:
        if polygon.geom_type == 'Polygon' and not polygon.is_empty:
            draw.polygon(pixels(polygon.exterior), fill=255)
            for hole in polygon.interiors:
                draw.polygon(pixels(hole), fill=0)
    return mask


def export_block(job, coverage, cache):
    z, left, top, cols, rows, extent = job
    width, height = TILE_SIZE * cols, TILE_SIZE * rows
    mask = mask_block(coverage, extent, width, height)
    if mask is not None and not mask.getbbox():
        return []
    block = cache / f'{z}-{left}-{top}-{cols}-{rows}.jpg'
    if block.exists():
        data = block.read_bytes()
    else:
        data = fetch(SOURCE + '/exportImage', {
            'bbox': ','.join(map(str, extent)), 'bboxSR': 3857, 'imageSR': 3857,
            'size': f'{width},{height}', 'format': 'jpg', 'compressionQuality': 94,
            'f': 'image', 'adjustAspectRatio': 'false',
        })
    result = []
    with Image.open(BytesIO(data)) as image:
        if image.format != 'JPEG' or image.size != (width, height):
            raise ValueError(f'Unexpected OSIP response for {block.name}: {image.format}, {image.size}')
        image.load()
        if not block.exists():
            pending = block.with_suffix('.part')
            pending.write_bytes(data)
            pending.replace(block)
        if mask is not None:
            image.putalpha(mask)
        for dx in range(cols):
            for dy in range(rows):
                crop = (dx * TILE_SIZE, dy * TILE_SIZE, (dx + 1) * TILE_SIZE, (dy + 1) * TILE_SIZE)
                if mask is not None and not mask.crop(crop).getbbox():
                    continue
                tile = image.crop(crop)
                encoded = BytesIO()
                tile.save(encoded, 'WEBP', quality=85, method=2)
                result.append((zxy_to_tileid(z, left + dx, top + dy), encoded.getvalue()))
    return result


def build(boundary, output, cache, jobs, high, revision, package_id, subset):
    geometry = shape(json.loads(boundary.read_text())['features'][0]['geometry'])
    if subset:
        west, south, east, north = subset
        if west >= east or south >= north:
            raise ValueError('Regional bounds must be WEST SOUTH EAST NORTH')
        geometry = geometry.intersection(box(*subset))
        if geometry.is_empty or geometry.area == 0:
            raise ValueError('Regional bounds must intersect Marion County')
    project = Transformer.from_crs(4326, 3857, always_xy=True)
    unproject = Transformer.from_crs(3857, 4326, always_xy=True)
    coverage = transform(project.transform, geometry).simplify(12, preserve_topology=True)
    geometry = transform(unproject.transform, coverage)
    bounds = geometry.bounds
    requests = list(blocks(coverage, bounds, LOW_ZOOM, high))
    print(f'{len(requests)} intersecting export blocks; Marion County through zoom {high}', flush=True)
    root = output / package_id
    root.mkdir(parents=True, exist_ok=True)
    cache.mkdir(parents=True, exist_ok=True)

    # The raster payload can exceed RAM. Keep tiles on disk and stream in PMTiles order.
    archive = root / 'aerial.pmtiles'
    pending = archive.with_suffix('.part')
    with TemporaryDirectory(dir=output) as temporary:
        with sqlite3.connect(Path(temporary) / 'tiles.sqlite') as index:
            index.execute('CREATE TABLE tile (id INTEGER PRIMARY KEY, data BLOB NOT NULL)')
            with ThreadPoolExecutor(max_workers=jobs) as pool:
                for i, tiles in enumerate(pool.map(lambda job: export_block(job, coverage, cache), requests), 1):
                    index.executemany('INSERT INTO tile VALUES (?, ?)', tiles)
                    index.commit()
                    if i % 10 == 0 or i == len(requests):
                        print(f'Encoded {i}/{len(requests)} blocks', flush=True)
            with pending.open('wb') as stream:
                writer = Writer(stream)
                for tile_id, data in index.execute('SELECT id, data FROM tile ORDER BY id'):
                    writer.write_tile(tile_id, data)
                west, south, east, north = bounds
                writer.finalize({
                    'tile_type': TileType.WEBP, 'tile_compression': Compression.NONE,
                    'min_zoom': LOW_ZOOM, 'max_zoom': high,
                    'min_lon_e7': round(west * 1e7), 'min_lat_e7': round(south * 1e7),
                    'max_lon_e7': round(east * 1e7), 'max_lat_e7': round(north * 1e7),
                    'center_zoom': 12, 'center_lon_e7': round((west + east) * 5e6),
                    'center_lat_e7': round((south + north) * 5e6),
                }, {'name': 'Marion County aerial', 'format': 'webp', 'attribution': ATTRIBUTION})
            tile_count = index.execute('SELECT count(*) FROM tile').fetchone()[0]
    pending.replace(archive)
    finish(root, {
        'id': package_id, 'name': 'Marion County aerial · OSIP 2024' + (f' · {package_id}' if subset else ''),
        'county': '41047',
        'bbox': bounds, 'minzoom': LOW_ZOOM, 'maxzoom': high, 'revision': revision,
    }, 'aerial', compact=True, tile_count=tile_count, imagery_source=SOURCE,
        imagery_capture_date='2024', attribution=ATTRIBUTION,
        coverage_geometry=json.loads(json.dumps(mapping(geometry)), parse_float=lambda value: round(float(value), 6)))
    print(f'{tile_count} tiles; {(output / (package_id + ".olepack")).stat().st_size:,} package bytes', flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('boundary', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--cache', type=Path, required=True)
    parser.add_argument('--jobs', type=int, default=4)
    parser.add_argument('--maxzoom', type=int, choices=range(LOW_ZOOM, 20), default=HIGH_ZOOM)
    parser.add_argument('--revision', type=int, default=1)
    parser.add_argument('--package-id', default=STANDARD_PACKAGE_ID)
    parser.add_argument('--bounds', type=float, nargs=4, metavar=('WEST', 'SOUTH', 'EAST', 'NORTH'))
    args = parser.parse_args()
    if not re.fullmatch(r'[a-z][a-z0-9-]{0,63}', args.package_id):
        parser.error('Provide a valid lowercase package ID')
    if args.bounds and args.package_id == STANDARD_PACKAGE_ID:
        parser.error('Use a separate package ID for a regional archive')
    build(args.boundary, args.output, args.cache, args.jobs, args.maxzoom, args.revision,
          args.package_id, args.bounds)

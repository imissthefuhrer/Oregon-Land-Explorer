"""Verify the delivered aerial-only package and sample the archive in each part of Marion."""
import argparse
import hashlib
from io import BytesIO
import json
from pathlib import Path
from tempfile import TemporaryFile
from zipfile import ZipFile

from PIL import Image, ImageStat
from pmtiles.reader import MmapSource, Reader
from pmtiles.tile import TileType
from shapely.geometry import Point, shape

from .imagery import tile_xy
from .packages import sha

SAMPLES = {
    'Gervais': (-122.898, 45.109),
    'Salem': (-123.035, 44.945),
    'Silver Falls': (-122.647, 44.876),
    'Detroit': (-122.152, 44.736),
    'Central Cascades': (-121.918, 44.779),
}


def verify(package):
    assert package.stat().st_size < 2 * 1024**3, 'County release asset exceeds GitHub’s asset limit'
    with ZipFile(package) as source, TemporaryFile() as payload:
        assert set(source.namelist()) == {'aerial.pmtiles', 'manifest.json'}
        manifest_bytes = source.read('manifest.json')
        assert len(manifest_bytes) <= 128 * 1024
        manifest = json.loads(manifest_bytes)
        assert manifest['kind'] == 'aerial' and manifest['county'] == '41047'
        digest = hashlib.sha256()
        with source.open('aerial.pmtiles') as stream:
            while data := stream.read(1024 * 1024):
                payload.write(data)
                digest.update(data)
        assert digest.hexdigest() == manifest['sha256']['aerial.pmtiles']
        payload.flush()
        reader = Reader(MmapSource(payload))
        header = reader.header()
        assert header['tile_type'] == TileType.WEBP
        assert header['addressed_tiles_count'] == manifest['tile_count']
        assert header['min_zoom'] == manifest['minzoom'] and header['max_zoom'] == manifest['maxzoom']
        coverage = shape(manifest['coverage_geometry'])
        assert coverage.is_valid
        samples = {}
        for name, (lon, lat) in SAMPLES.items():
            assert coverage.contains(Point(lon, lat)), name
            samples[name] = {}
            for zoom in {header['max_zoom'], header['min_zoom']}:
                data = reader.get(zoom, *tile_xy(lon, lat, zoom))
                assert data, (name, zoom)
                with Image.open(BytesIO(data)) as tile:
                    assert tile.format == 'WEBP' and tile.size == (256, 256)
                    assert max(ImageStat.Stat(tile.convert('RGB')).stddev) > 4
                samples[name][zoom] = len(data)
        for lon, lat in [(-123.6, 45.2), (-122.6, 45.24)]:
            assert not coverage.contains(Point(lon, lat))
            assert reader.get(header['max_zoom'], *tile_xy(lon, lat, header['max_zoom'])) is None
    return {'package': package.name, 'bytes': package.stat().st_size, 'sha256': sha(package),
            'imagery_source': manifest['imagery_source'], 'count': manifest['tile_count'],
            'maxzoom': manifest['maxzoom'], 'sample_webp_bytes': samples}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('package', type=Path)
    parser.add_argument('report', type=Path)
    args = parser.parse_args()
    result = json.dumps(verify(args.package), indent=2)
    args.report.write_text(result + '\n')
    print(result)

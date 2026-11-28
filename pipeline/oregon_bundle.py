"""Assemble one county installation ZIP from validated owner-free packages."""
import argparse
import json
from pathlib import Path
from zipfile import ZIP_STORED, ZipFile

from .packages import sha

LIMIT = 512 * 1024**2


def build(fips, output, archives):
    manifest = {'schema_version': 2, 'county': fips, 'id': 'county-' + fips,
                'parcel_count': 0, 'owner_count': 0, 'packages': []}
    files = {}
    for archive in archives:
        with ZipFile(archive) as package:
            m = json.loads(package.read('manifest.json'))
            if m['kind'] == 'parcels':
                if m['county'] != fips or m['owner_count'] != 0:
                    raise ValueError(f'{archive}: unexpected county or owner attributes')
                manifest['parcel_count'] += m['parcel_count']
            installed = sum(entry.file_size for entry in package.infolist())
        path = f'maps/{m["id"]}.olepack'
        if path in files:
            raise ValueError(f'Duplicate package {m["id"]}')
        files[path] = archive
        manifest['packages'].append({'id': m['id'], 'kind': m['kind'], 'path': path,
                                     'bytes': archive.stat().st_size, 'installed_bytes': installed,
                                     'sha256': sha(archive)})
    kinds = [entry['kind'] for entry in manifest['packages']]
    if kinds.count('vector') != 1 or kinds.count('parcels') != len(kinds) - 1 or not manifest['parcel_count']:
        raise ValueError('Each bundle needs one outdoor basemap and at least one parcel package')
    if sum(entry['installed_bytes'] for entry in manifest['packages']) > LIMIT:
        raise ValueError('Bundle exceeds Android staging limit')
    with ZipFile(output, 'x', compression=ZIP_STORED) as bundle:
        bundle.writestr('bundle.json', json.dumps(manifest, indent=2))
        bundle.writestr('SHA256SUMS.txt', ''.join(f'{e["sha256"]}  {e["path"]}\n' for e in manifest['packages']))
        for path, archive in files.items():
            bundle.write(archive, path)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('fips')
    parser.add_argument('output', type=Path)
    parser.add_argument('archives', nargs='+', type=Path)
    args = parser.parse_args()
    build(args.fips, args.output, args.archives)


if __name__ == '__main__':
    main()

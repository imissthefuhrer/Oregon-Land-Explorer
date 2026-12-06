"""Repack validated parcel SQLite files without changing rows or vector tiles."""
import argparse
from contextlib import closing
import json
from pathlib import Path
import shutil
import sqlite3
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile

from .packages import sha


def compact_database(before, after):
    with closing(sqlite3.connect(before.as_uri() + '?mode=ro', uri=True)) as source:
        source.execute('VACUUM INTO ?', (str(after),))
        with closing(sqlite3.connect(after.as_uri() + '?mode=ro', uri=True)) as compact:
            if compact.execute('PRAGMA integrity_check').fetchone() != ('ok',):
                raise ValueError(f'Invalid compact SQLite file: {after}')
            for pragma in ('application_id', 'user_version', 'table_list'):
                statement = f'PRAGMA {pragma}'
                if sorted(source.execute(statement)) != sorted(compact.execute(statement)):
                    raise ValueError(f'Compaction changed SQLite {pragma}')
            for table, order in (
                ('metadata', 'key'), ('parcels', 'id'), ('parcel_bounds', 'id'),
                ('parcel_cells', 'cell_x, cell_y, parcel_id'),
            ):
                statement = f'SELECT * FROM {table} ORDER BY {order}'
                for left, right in zip(source.execute(statement), compact.execute(statement), strict=True):
                    if left != right:
                        raise ValueError(f'Compaction changed a row in {table}')


def compact_package(source, destination):
    destination = destination.resolve()
    with TemporaryDirectory(prefix='ole-compact-', dir=destination.parent) as directory:
        stage = Path(directory)
        with ZipFile(source) as archive:
            manifest = json.loads(archive.read('manifest.json'))
            if manifest['schema_version'] != 3 or manifest['kind'] != 'parcels':
                raise ValueError(f'Expected validated parcel SQLite package: {source}')
            for name, checksum in manifest['sha256'].items():
                if name != Path(name).name:
                    raise ValueError(f'Unexpected nested package path: {name}')
                with archive.open(name) as src, (stage / name).open('wb') as dst:
                    shutil.copyfileobj(src, dst)
                if sha(stage / name) != checksum:
                    raise ValueError(f'Invalid package hash: {name}')
        database = stage / 'parcels.sqlite'
        compacted = stage / 'compact.sqlite'
        compact_database(database, compacted)
        if compacted.stat().st_size < database.stat().st_size:
            compacted.replace(database)
            manifest['sha256'][database.name] = sha(database)
        temporary = stage / destination.name
        with ZipFile(temporary, 'w', ZIP_DEFLATED) as archive:
            archive.writestr('manifest.json', json.dumps(manifest, indent=2))
            for name in sorted(manifest['sha256']):
                archive.write(stage / name, name)
        temporary.replace(destination)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    parser.add_argument('packages', type=Path, nargs='+')
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    for package in args.packages:
        compact_package(package, args.output / package.name)


if __name__ == '__main__':
    main()

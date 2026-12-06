"""Assemble one county installation ZIP from validated map packages."""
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
                if m['county'] != fips or not 0 <= m['owner_count'] <= m['parcel_count']:
                    raise ValueError(f'{archive}: unexpected county or owner count')
                manifest['parcel_count'] += m['parcel_count']
                manifest['owner_count'] += m['owner_count']
            if m['kind'] == 'public-land' and (m['county'] != '41000' or m['owner_count'] != 0):
                raise ValueError(f'{archive}: expected an owner-free statewide layer')
            installed = sum(entry.file_size for entry in package.infolist())
        if installed > LIMIT or archive.stat().st_size > 384 * 1024**2:
            raise ValueError(f'{archive}: package exceeds the Android staging limit')
        path = f'maps/{m["id"]}.olepack'
        if path in files:
            raise ValueError(f'Duplicate package {m["id"]}')
        files[path] = archive
        manifest['packages'].append({'id': m['id'], 'kind': m['kind'], 'path': path,
                                     'bytes': archive.stat().st_size, 'installed_bytes': installed,
                                     'sha256': sha(archive)})
    kinds = [entry['kind'] for entry in manifest['packages']]
    if kinds.count('vector') != 1 or not manifest['parcel_count'] or set(kinds) - {'vector', 'parcels', 'public-land'}:
        raise ValueError('Each bundle needs one basemap, county parcels and optional statewide public-land layers')
    if len(kinds) > 32:
        raise ValueError('Bundle exceeds Android package count limit')
    if 'public-land' in kinds:
        manifest['schema_version'] = 3
    installed_limit = 2 * LIMIT if manifest['schema_version'] == 3 else LIMIT
    if sum(entry['installed_bytes'] for entry in manifest['packages']) > installed_limit:
        raise ValueError('Bundle exceeds Android staging limit')
    with ZipFile(output, 'x', compression=ZIP_STORED) as bundle:
        bundle.writestr('bundle.json', json.dumps(manifest, indent=2))
        bundle.writestr('SHA256SUMS.txt', ''.join(f'{e["sha256"]}  {e["path"]}\n' for e in manifest['packages']))
        for path, archive in files.items():
            bundle.write(archive, path)
    if output.stat().st_size > LIMIT:
        output.unlink()
        raise ValueError('Bundle exceeds the Android 512 MiB download limit')


def main():
    from .ownership.audit import RULES, audit

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('fips')
    parser.add_argument('output', type=Path)
    parser.add_argument('archives', nargs='+', type=Path)
    parser.add_argument("--public-land", action="append", type=Path, default=[],
                        help="Existing statewide layer packages for audit, kept outside the county ZIP")
    parser.add_argument("--ownership-review", type=Path, help="Private output with original names and review cases")
    parser.add_argument("--ownership-report", type=Path, help="Override the aggregate ownership audit report path")
    parser.add_argument("--ownership-rules", type=Path, default=RULES,
                        help="Use a compatible reviewed ownership rules file")
    args = parser.parse_args()
    report = args.ownership_report or args.output.with_suffix(".ownership-audit.json")
    audit([*args.archives, *args.public_land], report, rules=args.ownership_rules, review=args.ownership_review,
          required_counties=[args.fips], compare_statewide_pairs=False)
    build(args.fips, args.output, args.archives)


if __name__ == '__main__':
    main()

"""Read the public Lincoln County WFS used by the county's map viewer."""
import json
from collections import Counter
from datetime import datetime, timezone
from urllib.parse import urlencode
from urllib.request import urlopen
from xml.etree import ElementTree

from shapely.prepared import prep
from shapely.geometry import shape

from .county import digest, repair


def extract(config, boundary):
    fields = config['fields']
    oid = config['wfs_id']
    requested = [oid, 'msGeometry', *fields.values()]
    where = {'service': 'WFS', 'version': '2.0.0', 'request': 'GetFeature', 'typeNames': config['wfs_type']}

    def request(**params):
        url = config['url'] + '&' + urlencode({**where, **params})
        with urlopen(url, timeout=150) as response:
            return response.read()

    def count():
        return int(ElementTree.fromstring(request(resultType='hits')).attrib['numberMatched'])

    retrieved = datetime.now(timezone.utc).isoformat()
    total = count()
    if total < config['minimum_records']:
        raise ValueError(f"Lincoln County WFS returned only {total} rows")
    county = prep(boundary.buffer(.001))
    features = []
    audit = {}
    previous = None
    skipped = {}
    offset = 0
    while offset < total:
        raw = request(outputFormat='application/json', srsName='EPSG:4326',
                      propertyName=','.join(requested), sortBy=f'{oid} A',
                      count=1000, startIndex=offset)
        try:
            rows = json.loads(raw)['features']
        except (ValueError, KeyError) as error:
            raise ValueError(f'Could not read the WFS GeoJSON page at row {offset}: {raw[:240]!r}') from error
        if not rows or offset + len(rows) > total:
            raise ValueError(f'Unexpected WFS page length at row {offset}: {len(rows)}')
        for row in rows:
            original = row['properties']
            source_id = int(original[oid])
            if previous is not None and source_id <= previous:
                raise ValueError(f'WFS returned a duplicate or out-of-order parcel ID at row {offset}')
            previous = source_id
            geometry = shape(row['geometry']) if row['geometry'] else None
            if geometry is None or geometry.is_empty or geometry.geom_type not in ('Polygon', 'MultiPolygon'):
                skipped[source_id] = 'empty' if geometry is None or geometry.is_empty else geometry.geom_type
                continue
            props = {'OBJECTID': source_id, **{target: original.get(field) for target, field in fields.items()}}
            owner = str(props['OWNERNAME'] or '').strip()
            props['OWNERNAME'] = owner if owner.casefold() not in {'', 'unknown', 'withheld', 'not available', 'n/a', 'null', 'none'} else None
            if props['OWNERNAME']:
                props['owner_source'] = 'Lincoln County assessment GIS'
                props['owner_data_status'] = 'County GIS owner field. Verify current ownership with the county assessor.'
            feature = {'type': 'Feature', 'id': source_id, 'properties': props, 'geometry': row['geometry']}
            geom, record = repair(feature)
            if not county.intersects(geom):
                raise ValueError(f'Parcel {source_id} does not intersect the county reference boundary')
            audit[str(source_id)] = record
            features.append(feature)
        offset += len(rows)
        if offset % 10000 == 0 or offset == total:
            print(f'Lincoln public WFS: reconciled {offset}/{total} rows', flush=True)
    if count() != total or len(features) < config['minimum_records'] or len(skipped) > total // 100:
        raise ValueError('Lincoln County source count changed or spatial coverage dropped during extraction')
    print('Lincoln WFS rows without usable polygons:', dict(Counter(skipped.values())), flush=True)
    return {'type': 'FeatureCollection', 'features': features}, audit, {
        'source': config['url'], 'publisher': config['publisher'], 'terms': config['terms'],
        'filters': where, 'retrieved_at': retrieved, 'source_editing_info': None, 'object_id_field': oid,
        'inventory_count': total, 'inventory_sha256': digest(sorted([int(key) for key in audit] + list(skipped))),
        'record_count': len(features), 'nonspatial_source_rows': len(skipped),
        'nonspatial_source_ids_sha256': digest(skipped), 'inventory_reconciled': True,
        'nonspatial_source_types': dict(Counter(skipped.values())),
        'owner_count': sum(bool(f['properties']['OWNERNAME']) for f in features),
        'repaired_polygons': sum(isinstance(record, dict) for record in audit.values()),
    }

"""Build audited source-scoped parcel and statewide public-land packages."""
import argparse
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import json
import math
from pathlib import Path

from shapely import get_parts
from shapely.affinity import translate
from shapely.geometry import box, mapping, shape
from shapely.prepared import prep
from shapely.ops import unary_union

from .county import digest, repair, request, write
from .packages import finish
from .parcels import FIELDS, fingerprint
from .parcel_tiles import CELL_SCALE, build_database, build_tiles, compact, validate_optimized

CONFIG = Path('regions/oregon-sources.json')
OREGON_ENVELOPE = (-125, 41.9, -116.4, 46.4)


def inventory(url, filters):
    response = request(url, **filters, returnIdsOnly='true')
    values = response.get('objectIds') or []
    count = request(url, **filters, returnCountOnly='true')['count']
    oid = response.get('objectIdFieldName')
    if not oid or not values or len(values) != len(set(values)) or len(values) != count:
        raise ValueError(f'Inconsistent object-ID inventory: {url} ({len(values)} IDs, {count} rows)')
    return oid, sorted(values)


def native_polygon_rows(response, oid):
    """Recover shapes the publisher's GeoJSON serializer cannot express."""
    from pyogrio.raw import read
    from shapely import from_wkb, make_valid

    if response.get('geometryType') != 'esriGeometryPolygon' or response['spatialReference']['wkid'] != 4326:
        raise ValueError('Expected native ArcGIS polygons in WGS84')
    by_id = {row['attributes'][oid]: row for row in response['features']}
    _, ids, shapes, _ = read(json.dumps(response).encode(), columns=[oid], return_fids=True)
    if set(ids) != set(by_id):
        raise ValueError('Native ArcGIS JSON IDs did not reconcile')
    result = []
    for source_id, encoded in zip(ids, shapes):
        geom = from_wkb(encoded) if encoded is not None else None
        unusable = geom is not None and (geom.is_empty or (not geom.is_valid and make_valid(geom).area == 0))
        result.append({'type': 'Feature', 'id': int(source_id), 'properties': by_id[source_id]['attributes'],
                       'geometry': None if geom is None or unusable else mapping(geom), 'unusable_geometry': unusable})
    return {'features': result, 'exceededTransferLimit': response.get('exceededTransferLimit', False)}


def extract(config, boundary=None):
    if config.get('bulk_driver') == 'polk-roll':
        from .polk_bulk import extract as extract_bulk
        return extract_bulk(config, boundary)
    if config.get('wfs_type'):
        from .lincoln_wfs import extract as extract_wfs
        return extract_wfs(config, boundary)
    source = config['url']
    query = source + '/query'
    filters = {'where': config.get('where', '1=1')}
    for_state = 'land_relation' in config
    if for_state and config['id'] in {'oregon-usfs', 'oregon-blm'}:
        filters.update(geometry=','.join(map(str, OREGON_ENVELOPE)), geometryType='esriGeometryEnvelope',
                       inSR=4326, spatialRel='esriSpatialRelIntersects')
    metadata = request(source)
    oid, ids = inventory(query, filters)
    alternate_query = config.get('alternate_url')
    if alternate_query:
        alternate_query += '/query'
        if inventory(alternate_query, filters) != (oid, ids):
            raise ValueError("County's two published ArcGIS endpoints disagree on inventory")

    fields = config['fields']
    definitions = {field['name']: field for field in metadata['fields']}
    requested = list(dict.fromkeys([oid, *fields.values()]))
    if not set(requested) <= set(definitions):
        raise ValueError(f'{source}: source schema changed, verify field mapping')
    if len(ids) < config.get('minimum_records', 1):
        raise ValueError(f'{source}: source count dropped below the configured coverage floor')

    codes = {}
    for field in requested:
        domain = definitions[field].get('domain') or {}
        codes[field] = {entry['code']: entry['name'] for entry in domain.get('codedValues', [])}

    retrieved = datetime.now(timezone.utc).isoformat()
    features, audit = [], {}
    outsiders = []
    excluded = 0
    missing_geometry = []
    collapsed_geometry = []
    location = prep(boundary.buffer(0.001)) if boundary is not None else None
    amounts = Counter()
    identifiers = defaultdict(set)
    duplicates = set()
    geometries = set()
    polygon_duplicates = 0

    def fetch(batch):
        params = dict(where='1=1', objectIds=','.join(map(str, batch)), outFields=','.join(requested),
                      outSR=4326, returnGeometry='true', returnZ='false', returnM='false', f='geojson')
        if config.get('where_ids'):
            params['where'] = f"{oid} IN ({params.pop('objectIds')})"
        try:
            response = request(query, **params)
        except RuntimeError as error:
            if not any(message in str(error) for message in ('Unable to perform query operation',
                                                              'Failed to execute query')):
                raise
            # ArcGIS GeoJSON fails on some formally present, degenerate source rings.
            if config.get('native_geometry_fallback'):
                try:
                    response = native_polygon_rows(request(query, **{**params, 'f': 'json'}), oid)
                except RuntimeError:
                    response = None
            else:
                response = None
            if response is None and alternate_query:
                try:
                    response = request(alternate_query, **params)
                except RuntimeError:
                    response = None
            if response is None:
                if len(batch) == 1:
                    raise ValueError(f'County ArcGIS could not return source geometry for ID {batch[0]}') from error
                middle = len(batch) // 2
                return fetch(batch[:middle]) + fetch(batch[middle:])
        rows = response['features']
        returned = [row['properties'][oid] for row in rows]
        if not response.get('exceededTransferLimit') and len(returned) == len(batch) and set(returned) == set(batch):
            return sorted(rows, key=lambda row: row['properties'][oid])
        if len(batch) == 1:
            raise ValueError(f'{source}: could not fetch object ID {batch[0]} (returned {returned})')
        # ArcGIS may truncate a geometry-heavy response below maxRecordCount.
        midpoint = len(batch) // 2
        return fetch(batch[:midpoint]) + fetch(batch[midpoint:])

    # Keep IDs and requests small, including across ArcGIS Online and Enterprise gateways.
    size = min(config.get('request_batch_size', 100), metadata.get('maxRecordCount') or 100)
    with ThreadPoolExecutor(max_workers=config.get('request_workers', 4)) as workers:
        for start in range(0, len(ids), size * 16):
            batches = [ids[i:i + size] for i in range(start, min(start + size * 16, len(ids)), size)]
            for rows in workers.map(fetch, batches):
                for row in rows:
                    original = row['properties']
                    source_id = original[oid]
                    if row['geometry'] is None or (config.get('allow_nonspatial') and shape(row['geometry']).is_empty):
                        if not for_state and not config.get('allow_nonspatial'):
                            raise ValueError(f'{source}: missing geometry for county parcel {source_id}')
                        missing_geometry.append(source_id)
                        if row.get('unusable_geometry'):
                            collapsed_geometry.append(source_id)
                        continue
                    props = {'OBJECTID': source_id}
                    for output, name in fields.items():
                        value = original[name]
                        props[output] = codes[name].get(value, value) if for_state else value
                    if 'OWNERNAME' in fields:
                        owner = str(props['OWNERNAME'] or '').strip()
                        props['OWNERNAME'] = owner if owner.casefold() not in {
                            '', 'unknown', 'not available', 'withheld', 'n/a', 'none', 'null',
                        } else None
                        if props['OWNERNAME']:
                            props['owner_data_status'] = 'Public county GIS owner field. Verify current ownership with the county assessor.'
                    if 'agency' in config:
                        props['agency'] = config['agency']
                    feature = {'type': 'Feature', 'id': source_id, 'properties': props, 'geometry': row['geometry']}
                    geom, record = repair(feature)
                    if location is not None and not location.intersects(geom):
                        if for_state:
                            excluded += 1
                            continue
                        outsiders.append(source_id)
                    if not for_state:
                        lot = props.get('TAXLOT')
                        account = props.get('TAXACCT') or props.get('parcel_number')
                        if not lot:
                            amounts['taxlot_missing'] += 1
                        if not account:
                            amounts['secondary_identifier_missing'] += 1
                        if lot:
                            if lot in identifiers:
                                duplicates.add(lot)
                            identifiers[lot].add(account)
                        polygon_hash = digest(row['geometry'])
                        polygon_duplicates += polygon_hash in geometries
                        geometries.add(polygon_hash)
                    audit[str(source_id)] = record
                    features.append(feature)
    if outsiders:
        raise ValueError(f'{source}: {len(outsiders)} parcel polygons do not intersect the county boundary buffer')
    repeat_metadata = request(source)
    if (inventory(query, filters) != (oid, ids)
            or repeat_metadata.get('editingInfo') != metadata.get('editingInfo')):
        raise ValueError(f'{source}: inventory or source edit date changed during extraction; retry')
    if len(features) < config.get('minimum_records', 1):
        raise ValueError(f'{source}: {len(features)} polygons match Oregon; '
                         f'{len(missing_geometry)} nonspatial and {excluded} outside out of {len(ids)} rows')
    report = {
        'source': source, 'publisher': config['publisher'], 'terms': config['terms'], 'filters': filters,
        'retrieved_at': retrieved, 'source_editing_info': metadata.get('editingInfo'),
        'object_id_field': oid, 'inventory_count': len(ids), 'inventory_sha256': digest(ids),
        'record_count': len(features), 'out_of_state_candidates_excluded': excluded,
        'owner_count': sum(bool(f['properties'].get('OWNERNAME')) for f in features),
        'nonspatial_source_rows': len(missing_geometry),
        'collapsed_source_polygon_rows': len(collapsed_geometry),
        'collapsed_source_polygon_id_sha256': digest(sorted(collapsed_geometry)),
        'nonspatial_source_ids_sha256': digest(sorted(missing_geometry)),
        'inventory_reconciled': len(ids) == len(features) + excluded + len(missing_geometry),
        'repaired_polygons': sum(isinstance(record, dict) for record in audit.values()),
        'parcel_identifiers': {**amounts, 'repeated_taxlots': len(duplicates),
                               'multiple_secondary_identifiers': sum(len(i - {None, ''}) > 1 for i in identifiers.values()),
                               'duplicate_coordinate_sequences': polygon_duplicates} if not for_state else None,
    }
    return {'type': 'FeatureCollection', 'features': features}, audit, report


def match_reported_owners(data, owner_data, owner_report):
    """Match the separately published owner snapshot to unchanged county parcels."""
    def identity(feature):
        props = feature['properties']
        fields = tuple(str(props.get(name) or '').strip().upper() for name in ('TAXLOT', 'TAXACCT'))
        return fields if all(fields) else None

    older = defaultdict(list)
    for feature in owner_data['features']:
        key = identity(feature)
        if key:
            older[key].append(feature)
    current = Counter(identity(feature) for feature in data['features'])
    edits = owner_report['source_editing_info'] or {}
    layer_edited = edits.get('dataLastEditDate')
    layer_date = datetime.fromtimestamp(layer_edited / 1000, timezone.utc).date().isoformat() if layer_edited else None
    matches = 0
    for feature in data['features']:
        key = identity(feature)
        candidates = older.get(key, [])
        if not key or current[key] != 1 or len(candidates) != 1:
            continue
        existing = candidates[0]
        name = existing['properties'].get('OWNERNAME')
        if not name:
            continue
        a, b = shape(feature['geometry']), shape(existing['geometry'])
        # The two published Tillamook services differ by about 1.7 m in WGS84.
        # Align only for comparison and reject changed shapes, including holes.
        dx, dy = a.centroid.x - b.centroid.x, a.centroid.y - b.centroid.y
        if math.hypot(dx, dy) > 2e-5:
            continue
        aligned = translate(b, dx, dy)
        if not a.equals_exact(aligned, tolerance=2e-7, normalize=True):
            if a.boundary.hausdorff_distance(aligned.boundary) > 2e-7:
                continue
            if a.symmetric_difference(aligned).area > 0.01 * min(a.area, aligned.area):
                continue
        fields = feature['properties']
        fields['REPORTED_OWNERNAME'] = name
        fields['owner_source'] = owner_report['source']
        fields['owner_data_status'] = (
            f"Matched tax lot, account and geometry to a public owner layer"
            f"{f' last edited {layer_date}' if layer_date else ''}. Ownership date unverified."
        )
        matches += 1
    return matches


def report_owner_snapshot(config, boundary, data, report):
    snapshot = config['reported_owner_source']
    names, _, metadata = extract({
        **config, **snapshot, 'fields': {**config['fields'], 'OWNERNAME': snapshot['owner_field']},
    }, boundary)
    matches = match_reported_owners(data, names, metadata)
    report.update(historical_owner_matches=matches, historical_owner_source=metadata)
    print(f"{config['id']}: {matches} historical owner matches", flush=True)


def enrich_party_records(config, boundary, data, report):
    """Join the county's party view by its two tax-lot keys and matching geometry."""
    party = config['party_source']
    rows, _, meta = extract({**config, **party}, boundary)
    def identity(feature):
        props = feature['properties']
        return tuple(str(props.get(k) or '').strip().upper() for k in ('TAXLOT', 'ORTAXLOT'))
    by_lot = defaultdict(list)
    for row in rows['features']:
        key = identity(row)
        if all(key):
            by_lot[key].append(row)
    ambiguous = owner_count = multiple = 0
    for row in data['features']:
        key = identity(row)
        if not all(key) or key not in by_lot:
            continue
        primary = shape(row['geometry'])
        names, accounts = set(), set()
        for party in by_lot[key]:
            other = shape(party['geometry'])
            if not primary.equals_exact(other, tolerance=2e-7, normalize=True) and (
                primary.boundary.hausdorff_distance(other.boundary) > 5e-7 or
                primary.symmetric_difference(other).area > min(primary.area, other.area) * .01
            ):
                ambiguous += 1
                continue
            props = party['properties']
            if props.get('OWNERNAME'):
                names.add(props['OWNERNAME'])
            if props.get('TAXACCT'):
                accounts.add(str(props['TAXACCT']))
        if not names:
            continue
        props = row['properties']
        props['owner_source'] = config['party_source']['url']
        if len(accounts) == 1:
            props['TAXACCT'] = next(iter(accounts))
        if len(names) == 1:
            props['OWNERNAME'] = next(iter(names))
            props['owner_data_status'] = 'County owner-party record matched by tax-lot keys and polygon.'
            owner_count += 1
        else:
            props['OWNER_PARTIES'] = sorted(names)
            props['owner_data_status'] = 'County owner-party records report multiple parties for this polygon: ' + '; '.join(sorted(names))
            multiple += 1
    report.update(owner_count=owner_count, multiple_owner_parcels=multiple,
                  ownership_geometry_mismatches=ambiguous, party_source_inventory=meta['inventory_count'])



def boundaries(config):
    field = config['county_boundary_field']
    result = request(config['county_boundary'] + '/query', where='fips_code BETWEEN 41001 AND 41071', outSR=4326,
                     outFields=f"{field},fips_code", returnGeometry='true', f='geojson')
    codes = {int(f['properties']['fips_code']) for f in result['features']}
    counties = {str(f['properties'][field]).strip().casefold().removesuffix(' county'): shape(f['geometry'])
                for f in result['features']}
    if (codes != set(range(41001, 41072, 2)) or len(counties) != 36
            or any(not g.is_valid or g.is_empty for g in counties.values())):
        raise ValueError('Oregon county reference must supply 36 valid boundaries')
    return counties


def indexed_public_polygons(data, audit):
    """Keep source IDs and hashes while bounding each exact Android SQLite row."""
    indexed, hashes = [], {}

    def partition(polygon, outline=None):
        w, s, e, n = polygon.bounds
        cells = (math.floor(e * CELL_SCALE) - math.floor(w * CELL_SCALE) + 1) * (
            math.floor(n * CELL_SCALE) - math.floor(s * CELL_SCALE) + 1)
        if cells <= 50000 and len(compact(mapping(polygon)).encode()) <= 768 * 1024:
            yield polygon, outline
            return
        if e - w >= n - s:
            middle = (w + e) / 2
            boxes = [box(w, s, middle, n), box(middle, s, e, n)]
        else:
            middle = (s + n) / 2
            boxes = [box(w, s, e, middle), box(w, middle, e, n)]
        halves = [(part, clip) for clip in boxes for part in get_parts(polygon.intersection(clip))
                  if part.geom_type == 'Polygon' and part.area > 0]
        if (len(halves) < 2 or any(not part.is_valid for part, _ in halves)
                or not math.isclose(sum(part.area for part, _ in halves), polygon.area, rel_tol=1e-9, abs_tol=1e-12)):
            raise ValueError('Could not partition a public-land polygon without changing coverage')
        if outline is None:
            outline = polygon.boundary
        for part, clip in halves:
            yield from partition(part, outline.intersection(clip).intersection(box(*part.bounds)))

    for feature in data['features']:
        source_id = feature['properties']['OBJECTID']
        geometry = shape(feature['geometry'])
        components = (piece for polygon in get_parts(geometry) for piece in partition(polygon))
        for index, (polygon, outline) in enumerate(components, 1):
            row_id = source_id * 1_000_000 + index
            if index >= 1_000_000 or not 0 < row_id < 2**63:
                raise ValueError(f'Cannot assign bounded component IDs for source record {source_id}')
            props = {**feature['properties'], 'OBJECTID': row_id, 'source_objectid': source_id}
            row = {'type': 'Feature', 'id': row_id, 'properties': props, 'geometry': mapping(polygon)}
            if outline is not None:
                row['render_outline'] = mapping(outline)
            indexed.append(row)
            hashes[str(row_id)] = fingerprint(row)
    source_hashes = {key: value['source_sha256'] if isinstance(value, dict) else value for key, value in audit.items()}
    return {**data, 'features': indexed}, hashes, source_hashes


def build(config, output, boundary, revision):
    data, audit, report = extract(config, boundary)
    if 'reported_owner_source' in config:
        report_owner_snapshot(config, boundary, data, report)
    if 'party_source' in config:
        original_attributes = {f['id']: {key: f['properties'].get(key) for key in FIELDS}
                               for f in data['features']}
        enrich_party_records(config, boundary, data, report)
        for feature in data['features']:
            key = str(feature['id'])
            original = audit[key]
            audit[key] = {**(original if isinstance(original, dict) else {'source_sha256': original}),
                          'source_properties': original_attributes[feature['id']],
                          'display_sha256': fingerprint(feature)}
    parts = parcel_parts(data['features'], config.get('part_size', len(data['features'])))
    reports = [publish_package(config, output, boundary, revision,
                {**data, 'features': rows}, {str(f['id']): audit[str(f['id'])] for f in rows}, report,
                f"-{i:02}" if len(parts) > 1 else "") for i, rows in enumerate(parts, 1)]
    if len(parts) > 1:
        write(output / (config['id'] + '-coverage.json'), {**report, 'packages': reports})


def parcel_parts(rows, maximum):
    if len(rows) <= maximum:
        return [rows]
    points = [shape(row['geometry']).representative_point() for row in rows]
    # Split on the longer physical dimension, without cutting parcel polygons or their IDs.
    x = [p.x for p in points]
    y = [p.y for p in points]
    axis = x if (max(x) - min(x)) * .71 > max(y) - min(y) else y
    rows = [r for _, r in sorted(zip(axis, rows), key=lambda pair: (pair[0], pair[1]['id']))]
    middle = len(rows) // 2
    return parcel_parts(rows[:middle], maximum) + parcel_parts(rows[middle:], maximum)


def publish_package(config, output, boundary, revision, data, audit, report, suffix):
    package_id = config['id'] + suffix
    root = output / package_id
    root.mkdir(parents=True, exist_ok=True)
    public = 'land_relation' in config
    kind = 'public-land' if public else 'parcels'
    bounds = [shape(f['geometry']).bounds for f in data['features']]
    if not public:
        # Preserve full parcel polygons; use the county outline to report coverage independently.
        report['county_reference_bbox'] = boundary.bounds
    bbox = [min(b[0] for b in bounds), min(b[1] for b in bounds), max(b[2] for b in bounds), max(b[3] for b in bounds)]
    report['geometry_bbox'] = bbox
    if config.get('partition_large_records'):
        data, audit, report['source_record_fingerprints'] = indexed_public_polygons(data, audit)
        report['indexed_polygon_count'] = len(data['features'])
    write(output / (config['id'] + '-coverage.json'), report)
    print(f"{config['id']}: downloaded {report['record_count']} source polygons", flush=True)
    manifest = {
        'id': package_id, 'name': config['name'] + (f" · Part {int(suffix[1:])}" if suffix else ""), 'kind': kind, 'bbox': bbox,
        'county': config.get('county', '41000'), 'revision': revision,
        'extracted_at': report['retrieved_at'], 'parcel_source': config['url'],
        'attribution': config['publisher'] + ' · ' + config['terms'],
        'minzoom': 8 if public else 12, 'maxzoom': 13 if public else 16,
        'parcel_schema': 'oregon-parcels-v2', 'parcel_count': len(data['features']),
        'owner_count': sum(bool(f['properties'].get('OWNERNAME')) for f in data['features']),
        'source_namespace': config['id'], 'identity_strategy': 'source-objectid-v1'
    }
    if public:
        manifest['land_relation'] = config['land_relation']
    if 'tile_extent' in config:
        manifest['tile_extent'] = config['tile_extent']
    if config.get('allow_subpixel_only_parcels'):
        manifest['allow_subpixel_only_parcels'] = True
    edits = report['source_editing_info'] or {}
    if edits.get('dataLastEditDate'):
        manifest['source_updated_at'] = datetime.fromtimestamp(edits['dataLastEditDate'] / 1000, timezone.utc).isoformat()
    write(root / 'source-record-hashes.json', audit)
    write(root / 'source-metadata.json', report)
    build_database(root / 'parcels.sqlite', data, audit, manifest)
    build_tiles(root / 'parcels.pmtiles', data, manifest)
    validation = validate_optimized(root, manifest)
    write(root / 'parcel-validation.json', validation)
    finish(root, manifest, kind, schema_version=3)
    if not suffix:
        write(output / (config['id'] + '-coverage.json'), {**report, **validation})
    print(f"{package_id}: {len(data['features'])} verified source polygons", flush=True)
    return {'id': package_id, 'parcel_count': manifest['parcel_count'], 'owner_count': manifest['owner_count'],
            'bbox': bbox, 'validation': validation}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source')
    parser.add_argument('output', type=Path)
    parser.add_argument('--revision', type=int, required=True)
    parser.add_argument('--audit-only', action='store_true')
    args = parser.parse_args()
    config = json.loads(CONFIG.read_text())
    selected = next((s for s in config['sources'] if s['id'] == args.source), None)
    if selected is None:
        parser.error(f'Unknown source {args.source}')
    counties = boundaries(config)
    boundary = counties[selected['county_name'].casefold()] if 'county_name' in selected else unary_union(list(counties.values()))
    if args.audit_only:
        _, _, report = extract(selected, boundary)
        write(args.output / (args.source + '-coverage.json'), report)
    else:
        build(selected, args.output, boundary, args.revision)


if __name__ == '__main__':
    main()

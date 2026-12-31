from shapely.geometry import MultiPolygon, Point, box, mapping, shape
from shapely.ops import unary_union

from pipeline.oregon_layers import indexed_public_polygons
from pipeline.parcels import fingerprint


def test_large_public_record_is_partitioned_without_filling_holes():
    hole = box(-121, 44, -120, 45)
    western = box(-123, 42, -119, 46).difference(hole)
    eastern = box(-117, 43, -116.5, 44)
    geometry = MultiPolygon([western, eastern])
    feature = {'type': 'Feature', 'properties': {'OBJECTID': 42}, 'geometry': mapping(geometry)}
    digest = fingerprint(feature)

    result, row_hashes, source_hashes = indexed_public_polygons({'features': [feature]}, {'42': digest})

    rows = result['features']
    assert len(rows) > 2
    assert {row['properties']['source_objectid'] for row in rows} == {42}
    assert len({row['id'] for row in rows}) == len(rows)
    assert {str(row['id']): fingerprint(row) for row in rows} == row_hashes
    assert source_hashes == {'42': digest}
    exact = unary_union([shape(row['geometry']) for row in rows])
    assert exact.equals(geometry)
    assert not exact.covers(Point(-120.5, 44.5))
    assert all(geometry.boundary.covers(shape(row['render_outline']))
               for row in rows if 'render_outline' in row)

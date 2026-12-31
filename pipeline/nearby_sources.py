"""Cache OSM evidence for nearby.py. Same snapshot as outdoor_paths.py."""
import osmium
import pickle
from collections import defaultdict

def access(tags):
    values = [tags.get(k) for k in ('access','foot')]
    if any(tags.get(k) for k in ('access:conditional','foot:conditional','seasonal')) or any(
        v and v not in ('yes','designated','permissive','public') for v in values):
        return -1
    return int(any(values))

def collect():
    layers=defaultdict(list)
    factory=osmium.geom.WKBFactory()
    types=osmium.osm
    keys='landuse natural leisure waterway highway tourism amenity access foot building water railway'.split()
    stream=(osmium.FileProcessor('output/or.pbf').with_locations('flex_mem').with_areas()
            .with_filter(osmium.filter.EntityFilter(types.WAY|types.AREA|types.NODE))
            .with_filter(osmium.filter.KeyFilter(*keys)))
    for item in stream:
        t=item.tags
        kinds=[]
        if item.is_area():
            if t.get('natural')=='wood' or t.get('landuse')=='forest': kinds.append('wood')
            if t.get('leisure') in ('park','nature_reserve'): kinds.append('park')
            if t.get('natural') in ('wetland','heath','scrub','grassland','dune'): kinds.append('wild')
            if t.get('natural')=='water': kinds.append('lake')
            if t.get('landuse') in ('residential','industrial','commercial','retail','quarry','farmland','orchard','vineyard','cemetery','military') or t.get('leisure')=='golf_course': kinds.append('built')
            if access(t)<0: kinds.append('blocked')
            if kinds and item.num_rings()[0]:
                try: data=bytes.fromhex(factory.create_multipolygon(item))
                except RuntimeError: continue
                for kind in kinds: layers[kind].append(data)
                if 'park' in kinds and t.get('name'): layers['names'].append((data,t['name'],access(t)))
            continue
        if t.get('tourism') in ('camp_site','picnic_site','caravan_site','attraction','theme_park') or t.get('amenity') in ('parking','toilets','restaurant','boat_rental') or t.get('highway')=='trailhead' or t.get('leisure') in ('playground','pitch','sports_centre'):
            kinds.append('facility')
        if item.is_node():
            if kinds: layers['facility'].append(bytes.fromhex(factory.create_point(item)))
            continue
        if t.get('building'): kinds.append('structure')
        h=t.get('highway')
        if h in ('primary','secondary','motorway','trunk') or t.get('railway')=='rail': kinds.append('major')
        elif h in ('residential','tertiary','unclassified','service','living_street'): kinds.append('road')
        if t.get('waterway') in ('river','stream','creek'): kinds.append('river')
        if not kinds: continue
        try: data=bytes.fromhex(factory.create_linestring(item))
        except RuntimeError: continue
        for kind in kinds: layers[kind].append(data)
    print({k:len(v) for k,v in layers.items()})
    with open('output/nearby.pkl','wb') as f: pickle.dump(dict(layers),f)

if __name__=='__main__': collect()

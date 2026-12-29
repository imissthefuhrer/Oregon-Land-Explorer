"""Cache contextual evidence from the same Oregon snapshot as outdoor_paths."""
import pickle
import osmium
from shapely.geometry import Polygon, LineString
from pipeline.outdoor_paths import classify

def collect():
    outdoor, developed, roads, routes = [], [], [], []
    hikes=set()
    for r in osmium.FileProcessor('output/or.pbf').with_filter(osmium.filter.EntityFilter(osmium.osm.RELATION)):
        if r.tags.get('route') in ('hiking','foot'):
            hikes.update(m.ref for m in r.members if m.type=='w')
    ways=osmium.FileProcessor('output/or.pbf').with_locations('flex_mem').with_filter(
        osmium.filter.EntityFilter(osmium.osm.WAY)).with_filter(
        osmium.filter.KeyFilter('highway','landuse','natural','leisure','amenity','boundary'))
    for w in ways:
        t=w.tags
        k=classify(t)
        if k=='road': continue
        if k:
            dest=routes
        elif t.get('highway') in ('residential','service','primary','secondary','tertiary','living_street'):
            dest=roads
        elif not w.is_closed(): continue
        elif t.get('natural') in ('wood','heath','scrub','wetland','grassland','dune') or t.get('landuse')=='forest' or t.get('leisure') in ('park','nature_reserve') or t.get('boundary') in ('national_park','protected_area'):
            dest=outdoor
        elif t.get('landuse') in ('residential','retail','commercial','industrial') or t.get('amenity') in ('parking','school','hospital','university'):
            dest=developed
        else: continue
        xy=[(n.lon,n.lat) for n in w.nodes if n.location.valid()]
        if len(xy)<2: continue
        if k:
            routes.append((LineString(xy).wkb,dict(t),w.id in hikes))
        elif dest is roads: roads.append(LineString(xy))
        elif len(xy)>3: dest.append(Polygon(xy))
    print(*(len(x) for x in (routes,outdoor,developed,roads)))
    pickle.dump((routes,outdoor,developed,roads),open('output/context.pkl','wb'))

if __name__=='__main__': collect()

def refine(k,t,hike,green,built,near_road,length):
    if k=='usfs': return k
    h=t['highway']
    if (h=='pedestrian' or t.get('footway') in ('crossing','sidewalk','traffic_island')
            or t.get('cycleway')=='crossing' or t.get('crossing') or t.get('sidewalk')=='separate'):
        return 'street'
    if k in ('motor','restricted'): return k
    if h=='track': return 'unknown'
    natural=t.get('surface') in ('dirt','earth','ground','mud','grass','rock','sand','woodchips','roots')
    signed=hike or t.get('sac_scale') or t.get('trail_visibility') or t.get('route')=='hiking'
    trail_name=any(word in t.get('name','').lower().split() for word in ('trail','greenway','hike','trailway'))
    remote=not built and not near_road
    outdoor=signed or green or trail_name or (natural and (remote or length>=80))
    if k=='shared':
        return 'shared' if outdoor or remote or (length>=120 and not built) else 'street'
    if not outdoor and not remote: return 'street'
    if h in ('cycleway','bridleway') or t.get('bicycle')=='designated' or t.get('horse')=='designated':
        return 'unknown'
    if outdoor or (remote and k=='walk' and length>=80): return 'walk'
    return 'unknown'

def contextualize(routes):
    import shapely as s
    import numpy as np
    data,green,built,roads=pickle.load(open('output/context.pkl','rb'))
    tags={key:(t,hike) for key,t,hike in data}
    geom=np.array([r[2] for r in routes],dtype=object)
    points=s.line_interpolate_point(geom,.5,normalized=True)
    def within(areas,distance=0):
        matches=np.zeros(len(points),bool)
        matches[s.STRtree(areas).query(points,predicate='dwithin',distance=distance)[0]]=True
        return matches
    green.extend(park_relations())
    woods=within(green)
    urban=within(built)
    nearby=within(roads,.00045)
    lengths=s.length(s.transform(geom,lambda xy:xy*[79500,111120]))
    result=[]
    for i,(k,name,g) in enumerate(routes):
        if k!='usfs':
            t,hike=tags[g.wkb]
            k=refine(k,t,hike,woods[i],urban[i],nearby[i],lengths[i])
        result.append((k,name,g))
    return result

def park_relations():
    """Assemble split park/woodland rings, including interior exclusions."""
    from shapely import from_wkb
    factory=osmium.geom.WKBFactory()
    evidence=[('leisure','nature_reserve'),('leisure','park'),('landuse','forest'),('natural','wood')]
    areas=(osmium.FileProcessor('output/or.pbf').with_locations('flex_mem')
           .with_areas(osmium.filter.TagFilter(*evidence))
           .with_filter(osmium.filter.EntityFilter(osmium.osm.AREA))
           .with_filter(osmium.filter.TagFilter(*evidence)))
    result=[]
    for area in areas:
        if area.from_way() or not area.num_rings()[0]: continue
        result.append(from_wkb(factory.create_multipolygon(area)))
    return result

"""Run from project root with output/or.pbf (Geofabrik Oregon) and overview counties."""
import json
import pickle
from shapely.geometry import LineString, shape
from shapely import union_all, prepare

def classify(t):
    h=t.get('highway')
    foot=t.get('foot')
    if h not in ('path','footway','pedestrian','steps','cycleway','bridleway','track'):
        return
    if t.get('area')=='yes' or t.get('indoor')=='yes':
        return
    motor=t.get('motor_vehicle',t.get('vehicle'))
    if h=='track' and not (motor in ('no','private') and foot in ('designated','yes')):
        return 'road'
    if foot in ('no','private','customers','permit','use_sidepath') or t.get('access') in ('no','private','customers','permit','military','residents','destination') or t.get('foot:conditional'):
        return 'restricted'
    if motor in ('yes','designated','permissive') or t.get('motorcycle') in ('yes','designated'):
        return 'motor'
    if h in ('cycleway','bridleway') or t.get('bicycle')=='designated' or t.get('horse')=='designated':
        return 'shared' if foot in ('yes','designated','permissive') else 'unknown'
    if h=='path' and foot not in ('designated','yes','permissive') and not t.get('sac_scale'):
        return 'unknown'
    if t.get('footway') in ('sidewalk','crossing') or h=='pedestrian':
        return 'street'
    return 'walk'

if __name__=='__main__':
    import osmium
    state=union_all([shape(i['geometry']) for i in json.load(open('output/counties.json'))['features']])
    prepare(state)
    data=[]
    f=osmium.FileProcessor('output/or.pbf').with_locations('flex_mem').with_filter(osmium.filter.EntityFilter(osmium.osm.WAY)).with_filter(osmium.filter.TagFilter(*[('highway',k) for k in 'footway path pedestrian steps cycleway bridleway track'.split()]))
    for w in f:
        k=classify(w.tags)
        if not k: continue
        pts=[(n.lon,n.lat) for n in w.nodes if n.location.valid()]
        if len(pts)<2: continue
        line=LineString(pts)
        if line.length and state.intersects(line):
            data.append((k,w.tags.get('name',''),line))
    pickle.dump(data,open('output/paths.pkl','wb'))
    print(len(data))

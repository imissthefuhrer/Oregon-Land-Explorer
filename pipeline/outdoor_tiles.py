"""Produce the separate statewide PMTiles archive. No parcel inputs."""
import glob
import json
import pickle
from collections import Counter
import numpy as np
import pyogrio.raw as ogr
import shapely as s
from pmtiles.convert import mbtiles_to_pmtiles

routes=pickle.load(open('output/paths.pkl','rb'))
state=s.union_all([s.from_geojson(json.dumps(f['geometry'])) for f in json.load(open('output/counties.json'))['features']])
# Local equirectangular metres, suitable for proximity screening and approximate lengths.
def metres(lines):
    return s.transform(lines,lambda xy:xy*[79500,111120])
index=s.STRtree(metres([row[2] for row in routes]))
routes=[r for r in routes if r[0]!='road']
m,_,geom,cols=ogr.read(glob.glob('output/fs/*.shp')[0],columns='TRAIL_NAME TRAIL_TYPE TERRA_MOTO HIKER_PEDE HIKER_PE_1 HIKER_PE_4 ALLOWED_TE'.split(),bbox=(-124.8,42,-116.4,46.3))
a=dict(zip(m['fields'],cols))
candidate=0
seen=set()
for i,b in enumerate(geom):
    if a['TRAIL_TYPE'][i]!='TERRA' or a['TERRA_MOTO'][i]!='N' or '1' not in str(a['ALLOWED_TE'][i]) or a['HIKER_PE_4'][i]:
        continue
    if b in seen: continue
    seen.add(b)
    for line in s.get_parts(s.intersection(state,s.from_wkb(b))):
        if line.geom_type!='LineString' or line.is_empty: continue
        candidate+=metres(line).length
        xy=s.get_coordinates(s.segmentize(line,.00019))
        mid=s.points((xy[:-1]+xy[1:])*[39750,55560])
        keep=np.ones(len(mid),bool)
        keep[index.query(mid,predicate='dwithin',distance=35)[0]]=False
        for start,end in np.flatnonzero(np.diff(np.r_[False,keep,False])).reshape(-1,2):
            segment=s.LineString(xy[start:end+1])
            if metres(segment).length>=100:
                routes.append(('usfs',a['TRAIL_NAME'][i],segment))
print('USFS candidate km',candidate/1000,flush=True)
from pipeline.route_context import contextualize
routes=contextualize(routes)
k,n,g=map(np.array,zip(*routes))
length=s.length(metres(g))
for key in sorted(set(k)):
    mask=k==key
    print(key,Counter(bool(name) for name in n[mask]),round(length[mask].sum()/1000,1),flush=True)
pickle.dump(routes,open('output/combined.pkl','wb'))
ogr.write('output/routes.mbtiles',s.to_wkb(g),[k],['k'],layer='routes',driver='MVT',geometry_type='LineString',crs='EPSG:4326',dataset_options={'FORMAT':'MBTILES','MINZOOM':'10','MAXZOOM':'14','MAX_FEATURES':'100000','MAX_SIZE':'2000000'})
mbtiles_to_pmtiles('output/routes.mbtiles','android/app/src/main/res/raw/routes.pmtiles',14)

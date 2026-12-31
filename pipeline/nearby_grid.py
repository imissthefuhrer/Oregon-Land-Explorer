"""100 m screening grid. Keep source geometry for all mapped anchors."""
from pathlib import Path
import pickle, sqlite3, json
import shapely as s
import numpy as np
from rasterio.features import rasterize
from affine import Affine
from pipeline.nearby_sources import access

ROOT=Path('android/app/src/main/res/raw')
CACHE=Path('output/nearby')
GRID=Affine(1/800,0,-125,0,-1/1111,46.5)
SHAPE=(5200,7200)

def burn(key, geoms, touch=False):
    out=np.zeros(SHAPE,'uint8')
    for i in range(0,len(geoms),10000):
        rasterize(geoms[i:i+10000],out=out,transform=GRID,all_touched=touch)
    np.save(CACHE/key,out)
    print(key,len(geoms),out.sum(),flush=True)

def prepare():
    CACHE.mkdir(exist_ok=True)
    layers=pickle.load(open('output/nearby.pkl','rb'))
    for key in sorted(set(layers)-{'names'}):
        burn(key,s.from_wkb(layers.pop(key)),key=='blocked')
    parks=[(s.from_wkb(g),n,a) for g,n,a in layers['names']]
    burn('localpark',[g for g,n,a in parks if g.area<.01])
    pickle.dump(parks,open(CACHE/'parks','wb'))
    state=[s.from_geojson(json.dumps(f['geometry'])) for f in json.load(open('output/counties.json'))['features']]
    burn('state',state)
    with sqlite3.connect(f'file:{ROOT}/discovery.sqlite?mode=ro',uri=True) as db:
        burn('feature',[s.Point(x,y) for x,y in db.execute("select x,y from spots where kind in ('Arch','Cave','Cliff','Waterfall','Summit','Viewpoint','Pillar','Rock','Beach','Spring')")])
    routes=pickle.load(open('output/combined.pkl','rb'))
    tags={g:access(t) for g,t,_ in pickle.load(open('output/context.pkl','rb'))[0]}
    trails=[]
    avoid=[]
    for k,n,g in routes:
        a=tags.get(g.wkb,0)
        if k=='restricted' or a<0: avoid.append(g)
        elif k in ('walk','shared','usfs'):
            trails.append((g,n or '',a))
    burn('restricted',avoid)
    burn('trail',[g for g,n,a in trails])
    burn('unnamed',[g for g,n,a in trails if not n])
    pickle.dump(trails,open(CACHE/'trails','wb'))

if __name__=='__main__': prepare()

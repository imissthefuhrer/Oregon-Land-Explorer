"""Supplement point landmarks missing from the name index, using direct node positions."""
import json
import osmium
import re
import sqlite3
import shapely as s

db=sqlite3.connect('android/app/src/main/res/raw/discovery.sqlite')
areas=json.load(open('output/counties.json'))['features']
index=s.STRtree([s.from_geojson(json.dumps(f['geometry'])) for f in areas])
# Oregon FIPS codes are consecutive odd numbers in county name order.
names=[r[0] for r in db.execute("select distinct county from spots where kind='Summit' order by county")]
assert len(names)==36
kinds={'rock':('Rock',11),'stone':('Rock',12),'cave_entrance':('Cave',13),'saddle':('Gap',11),'ridge':('Ridge',12),'arch':('Arch',11),'cliff':('Cliff',11)}
f=osmium.FileProcessor('output/or.pbf',osmium.osm.NODE).with_filter(osmium.filter.TagFilter(*[('natural',k) for k in kinds],('mountain_pass','yes')))
for n in f:
    name=n.tags.get('name')
    if not name or n.tags.get('access') in ('no','private'): continue
    x,y=n.location.lon,n.location.lat
    ids=index.query(s.Point(x,y),predicate='within')
    if not len(ids): continue
    county=names[int(areas[ids[0]]['properties']['fips'][-3:])//2]
    key=re.sub('[^a-z0-9]+',' ',name.lower().replace("'","").replace("’","")).strip()
    if db.execute('select 1 from spots where key=? and abs(x-?)<.01 and abs(y-?)<.01',(key,x,y)).fetchone(): continue
    kind,z=kinds.get(n.tags.get('natural'),('Gap',11))
    row=db.execute('insert into spots values(?,?,?,?,?,?,?,?)',(name,kind,county,x,y,z,key,'')).lastrowid
    db.execute('insert into words(docid,tokens) values(?,?)',(row,key))
db.commit()
print(db.total_changes)

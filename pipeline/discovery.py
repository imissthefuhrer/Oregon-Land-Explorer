"""Build Android discovery.sqlite from Geofabrik Oregon PBF (ODbL), USGS DomesticNames_OR_Text.zip and US Census county GeoJSON (Plotly geojson-counties-fips.json). Requires osmium, shapely."""
import csv, io, json, osmium, re, sqlite3, sys, zipfile
from shapely.geometry import shape, Point, Polygon
from shapely.strtree import STRtree
pbf,gn,counties,target=sys.argv[1:]
areas=[(shape(f['geometry']),f['properties']['NAME']) for f in json.load(open(counties))['features'] if f['id'].startswith('41')]
tree=STRtree([a for a,n in areas])
def county(x,y):
    p=Point(x,y)
    i=tree.nearest(p)
    return areas[i][1] if areas[i][0].distance(p)<.025 else None

def norm(name):
    return re.sub(r'[^a-z0-9]+',' ',name.lower().replace("'","").replace("’","")).strip()
rows={}
def add(name,cat,z,x,y,aliases='',area=None):
    if not (-124.85<x<-116.4 and 41.95<y<46.35):return
    area=area or county(x,y)
    if not area:return
    if cat=="Forest" and area=="Benton" and "Research Forest" in name:
        aliases+=" McDonald-Dunn Research Forest"
    if name.startswith("Saint "):aliases+=" "+name.replace("Saint ","St ").replace("Fish ","")
    if name.startswith("Mount "):aliases+=" Mt "+name[6:]
    key=(norm(name),cat,area)
    if key not in rows or rows[key][5]>z:
        rows[key]=(name,cat,area,x,y,z,norm(name),norm(aliases))

def classify(t,name):
    n=name.lower()
    if t.get('place') in ('city','town','village','hamlet','isolated_dwelling','locality'):
        pop=int(re.sub('[^0-9]','',t.get('population','')) or 0)
        return 'Community', 5 if pop>=70000 else 6 if pop>=20000 else 7 if pop>=5000 else {'city':7,'town':8,'village':10,'hamlet':11}.get(t.get('place'),13)
    if t.get('highway')=='trailhead' or n.endswith(('trailhead','trail head')):return 'Trailhead',11
    if t.get('leisure')=='slipway' or n.endswith(('boat ramp','boat launch','river access','boat landing')):return 'Boat access',11
    if t.get('tourism') in ('camp_site','caravan_site') or n.endswith(('campground','camp ground')):return 'Camping',11
    if t.get('tourism')=='picnic_site' or 'day use area' in n or 'day-use area' in n:return 'Day use',11
    if t.get('highway')=='track' and 'trail' not in n:return 'Forest & farm road',17
    if t.get('highway') in ('path','footway','bridleway','cycleway','track','steps') or t.get('route') in ('hiking','foot'):return 'Trail',14
    if t.get('highway') or t.get('building'):return
    if n.endswith(('national forest','state forest','research forest','experimental forest')):return 'Forest',8
    if re.search(r'state (park|recreation|heritage|scenic|natural)|national (park|monument|recreation)|wildlife (area|refuge)|national wildlife| wilderness$',n):return 'Park & reserve',8
    if t.get('leisure') in ('park','nature_reserve') or t.get('boundary') in ('national_park','protected_area') or n.endswith(('natural area','preserve','recreation area','wayside')):return 'Park & reserve',11
    if t.get('natural')=='water' or t.get('landuse')=='reservoir':return 'Lake & pond',10 if n.endswith(('lake','reservoir')) else 13
    if t.get('natural')=='waterfall' or t.get('waterway')=='waterfall':return 'Waterfall',10
    if t.get('natural')=='peak':return 'Summit',9 if float(re.match(r'\d+',t.get('ele','0'))[0] if re.match(r'\d+',t.get('ele','0')) else 0)>2200 else 12
    if t.get('tourism')=='viewpoint':return 'Viewpoint',11
    if t.get('waterway')=='river':return 'River & stream',14

relations={}
needed={}
for r in osmium.FileProcessor(pbf,osmium.osm.RELATION):
    name=r.tags.get('name')
    if not name:continue
    kind=classify(r.tags,name)
    if kind:
        ids=[m.ref for m in r.members if m.type=='w' and m.role!='inner']
        relations[r.id]=(dict(r.tags),kind,ids)
        needed.update(dict.fromkeys(ids))
def insert(t,kind,xy):
    add(t['name'],*kind,*xy,' '.join(t.get(k,'') for k in ('alt_name','short_name','official_name','loc_name','old_name','name:en')))
for o in osmium.FileProcessor(pbf,osmium.osm.NODE|osmium.osm.WAY).with_locations('flex_mem').with_filter(osmium.filter.KeyFilter('name','boundary','highway','natural','landuse','leisure','waterway')):
    name=o.tags.get('name')
    kind=classify(o.tags,name) if name else None
    if o.is_node():
        if kind:insert(o.tags,kind,(o.location.lon,o.location.lat))
    elif kind or o.id in needed:
        pts=[(n.lon,n.lat) for n in o.nodes if n.location.valid()]
        if not pts:continue
        xy=pts[len(pts)//2]
        if len(pts)>3 and pts[0]==pts[-1]:
            xy=Polygon(pts).representative_point().coords[0]
        if o.id in needed:needed[o.id]=xy
        if kind:insert(o.tags,kind,xy)
missing=[i for i,v in needed.items() if not v]
for w in osmium.FileProcessor(pbf,osmium.osm.NODE|osmium.osm.WAY).with_locations('flex_mem').with_filter(osmium.filter.EntityFilter(osmium.osm.WAY)).with_filter(osmium.filter.IdFilter(missing)):
    pts=[(n.lon,n.lat) for n in w.nodes if n.location.valid()]
    if pts:needed[w.id]=Polygon(pts).representative_point().coords[0] if len(pts)>3 and pts[0]==pts[-1] else pts[len(pts)//2]
for t,kind,ids in relations.values():
    pts=[needed[i] for i in ids if needed[i]]
    if pts:
        xy=pts[len(pts)//2]
        if len(pts)>1 and kind[0] in ('Forest','Park & reserve'):
            xy=tuple(sum(v)/len(v) for v in zip(*pts))
        insert(t,kind,xy)
print('OSM',len(rows),flush=True)
with zipfile.ZipFile(gn) as archive:
    for f in csv.DictReader(io.TextIOWrapper(archive.open(archive.namelist()[0]),encoding='utf-8-sig'),delimiter='|'):
        if f['state_name']!='Oregon':continue
        kind=f['feature_class']
        cat,z={'Falls':('Waterfall',10),'Lake':('Lake & pond',12),'Reservoir':('Lake & pond',12),'Stream':('River & stream',16),'Populated Place':('Community',13),'Summit':('Summit',12),'Forest':('Forest',9)}.get(kind,(kind,15))
        if cat in ('Census','Civil'):continue
        if cat=='Lake & pond' and any((norm(f['feature_name']),cat,c) in rows for _,c in areas):
            if cat=='Lake & pond' and (norm(f['feature_name']),cat,f['county_name']) not in rows:
                for k,r in list(rows.items()):
                    if k[:2]==(norm(f['feature_name']),cat) and abs(r[3]-float(f['prim_long_dec']))<0.01 and abs(r[4]-float(f['prim_lat_dec']))<0.01:del rows[k]
        add(f['feature_name'],cat,z,float(f['prim_long_dec']),float(f['prim_lat_dec']),area=f['county_name'])
db=sqlite3.connect(target)
db.executescript('''
DROP TABLE IF EXISTS spots;
DROP TABLE IF EXISTS words;
CREATE TABLE spots(name TEXT,kind TEXT,county TEXT,x REAL,y REAL,z INTEGER,key TEXT,aliases TEXT);
CREATE INDEX visible ON spots(z,y,x);
CREATE VIRTUAL TABLE words USING fts4(tokens);
''')
db.executemany('insert into spots values(?,?,?,?,?,?,?,?)',sorted(rows.values(),key=lambda r:r[5]))
db.execute("insert into words(docid,tokens) select rowid,key||' '||aliases from spots")
db.execute("insert into words(words) values('optimize')")
db.executescript('''UPDATE spots SET z=10 WHERE kind='River & stream' AND key LIKE '% river' AND z=14;
UPDATE spots SET z=8 WHERE kind='Summit' AND key LIKE 'mount %' AND z>8;
UPDATE spots SET z=10 WHERE kind='Lake & pond' AND (key LIKE '% lake' OR key LIKE '% reservoir') AND z>10;''')
db.commit()
db.execute('vacuum')
print(len(rows))

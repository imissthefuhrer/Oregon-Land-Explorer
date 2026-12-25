"""Build presentation hints for the unchanged v0.13 index. Inputs Oregon Geofabrik PBF, discovery.sqlite, output TSV."""
import osmium,sqlite3,sys,json,subprocess,html,re,collections,math
from shapely import from_wkb
from shapely.geometry import Polygon
pbf,db,out=sys.argv[1:]
def key(s):return re.sub('[^a-z0-9]+',' ',s.lower().replace("'","").replace("’","")).strip()
byname=collections.defaultdict(list)
for i,k,cat,x,y in sqlite3.connect(db).execute('select rowid,key,kind,x,y from spots'):
    if cat in ('Lake & pond','Park & reserve','Camping','Trailhead','Boat access','Day use','Viewpoint','Trail','Waterfall'):byname[k].append((i,cat,x,y))
hints={}
restricted=set()
def match(name,x,y,radius):
    for i,cat,a,b in byname[key(name)]:
        if math.hypot((a-x)*79,(b-y)*111)<radius:yield i,cat
factory=osmium.geom.WKBFactory()
for o in osmium.FileProcessor(pbf).with_areas().with_filter(osmium.filter.KeyFilter('name')):
    t=o.tags
    name=t['name']
    if key(name) not in byname:continue
    access=t.get('access','')
    water=t.get('natural')=='water' or t.get('landuse')=='reservoir'
    if not access and not water:continue
    area=0
    if o.is_node():x,y=o.location.lon,o.location.lat
    elif o.is_area():
        try:g=from_wkb(factory.create_multipolygon(o))
        except Exception:continue
        x,y=g.representative_point().coords[0]
        area=g.area*8700
    elif o.is_way() and len(o.nodes) and not o.is_closed():
        n=o.nodes[len(o.nodes)//2]
        if not n.location.valid():continue
        x,y=n.lon,n.lat
    else:continue
    for i,cat in match(name,x,y,0.25):
        if access in ('no','private','customers','permit','members'):restricted.add(i)
        if water and cat=='Lake & pond' and area>=1:hints[i]='large'
        if access in ('yes','public','permissive') and not water and not t.get('building') and (t.get('leisure') or t.get('tourism') or t.get('highway')=='trailhead' or t.get('amenity')=='boat_rental'):
            hints[i]='mapped'
def get(url):return subprocess.check_output(["curl","--retry","2","-fsSL",url]).decode()
parks=json.JSONDecoder().raw_decode(get('https://stateparks.oregon.gov/index.cfm?do=visit.find').split('serverData.parksList = ')[1])[0]
for p in parks:
    if p['park_status_descr'].strip() not in ('Open','Reduction in Services/Facilities'):continue
    for i,cat in match(p['park_name'],p['park_longitude'],p['park_latitude'],6):
        if cat=='Park & reserve':hints[i]='oprd'
for zone in ['willamette','oregon-central','oregon-northeast','oregon-northwest','oregon-southeast','oregon-southwest']:
    page=get('https://myodfw.com/articles/easy-angling-'+zone+'-zone')
    for title in re.findall('<h3>(.*?)</h3>',page):
        matches=byname[key(html.unescape(re.sub('<.*?>','',title)))]
        if len(matches)==1 and matches[0][1]=='Lake & pond':hints[matches[0][0]]='odfw'
for i in restricted:hints[i]='restricted'
print(collections.Counter(hints.values()))
with open(out,'w') as f:
    for i,hint in sorted(hints.items()):print(i,hint,sep='\t',file=f)

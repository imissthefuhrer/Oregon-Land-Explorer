"""Run once on the v0.14.0 database, preserving priority rowids."""
import collections
import json
import re
import sqlite3

db=sqlite3.connect('android/app/src/main/res/raw/discovery.sqlite')
assert db.execute("select count(*) from spots where kind='Boat access'").fetchone()[0]==259
db.executescript("""
UPDATE spots SET z=min(z,10) WHERE kind in ('Summit','Pillar','Waterfall','Trailhead');
UPDATE spots SET z=min(z,11) WHERE kind in ('Cliff','Arch','Cape','Viewpoint','Gap','Crater','Park & reserve');
UPDATE spots SET z=min(z,12) WHERE kind in ('Ridge','Trail','Glacier','Rapids');
UPDATE spots SET z=min(z,13) WHERE kind='River & stream';
""")
counts=collections.Counter()
seen=set()
for file in ('boats','more'):
    for f in json.load(open('output/'+file+'.json'))['features']:
        t=f['properties']
        if t['public_display']!='Yes' or t['globalid'] in seen: continue
        seen.add(t['globalid'])
        name=t['name']
        x,y=f['geometry']['coordinates']
        launch=t['launch_type']
        hand=launch in ('Hand Carry Boat Launch','Floating Kayak Dock') or t['HAND']=='Yes'
        if t['oa_status'] in ('Closed','Restricted','Update') or 'private' in str((name,t['owner'],t['manager'])).lower():
            kind,z='Boating · check restrictions',15
        elif t['NONMOTOR']=='Yes' or (hand and t['RAMP']!='Yes'):
            kind,z='Hand carry / nonmotor',9
        elif t['RAMP']=='Yes' and hand:
            kind,z='Ramp + hand carry',10
        elif launch=='Trailered Boat Launch':
            kind,z='Trailered ramp',10
        elif t['RAMP']=='Yes' or launch=='Hoist':
            kind,z='Boat facility',11
        elif t['facility_type']=='STTU Dock':
            kind,z='Dock · launch unknown',14
        else: continue
        counts[kind]+=1
        # Prefer the agency site over nearby untyped points. Keep the old aliases.
        old=db.execute("select rowid,name from spots where kind='Boat access' and ((x-?)*79000)*((x-?)*79000)+((y-?)*111000)*((y-?)*111000)<22500",(x,x,y,y)).fetchall()
        for row,_ in old:
            db.execute('delete from words where docid=?',(row,))
            db.execute('delete from spots where rowid=?',(row,))
        def norm(text):
            return re.sub('[^a-z0-9]+',' ',text.lower().replace("'","").replace("’","")).strip()
        key=norm(name)
        aliases=norm(' '.join(filter(None,[t['name_alias'],t['waterway_name'],kind,'boat',launch,*[n for _,n in old],
            'kayak canoe paddle' if hand or t['NONMOTOR']=='Yes' else None])))
        row=db.execute('insert into spots values(?,?,?,?,?,?,?,?)',(name,kind,t['county'] or 'Unknown',x,y,z,key,aliases)).lastrowid
        db.execute('insert into words(docid,tokens) values(?,?)',(row,key+' '+aliases))
print(counts,db.execute("select count(*) from spots where kind='Boat access'").fetchone())
db.commit()

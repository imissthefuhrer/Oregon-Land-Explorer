"""Build offline Nearby Discovery from the cached Oregon evidence grid."""
from collections import defaultdict
import pickle, sqlite3, sys
import numpy as np
from scipy import ndimage as nd
import shapely as s
from pipeline.nearby_grid import GRID, CACHE, SHAPE, ROOT

def networks(trails):
    # Join only at shared vertices, never bridge gaps at crossings or across rivers.
    parent=list(range(len(trails)))
    def root(i):
        while parent[i]!=i:
            parent[i]=parent[parent[i]]
            i=parent[i]
        return i
    ends={}
    for i,(g,_,_) in enumerate(trails):
        for p in (g.coords[0],g.coords[-1]):
            parent[root(i)]=root(ends.setdefault(p,i))
    for i,(g,_,_) in enumerate(trails):
        for p in g.coords:
            if p in ends: parent[root(i)]=root(ends[p])
    groups=defaultdict(list)
    for i,(g,name,a) in enumerate(trails):
        length=s.transform(g,lambda xy:xy*[79500,111120]).length
        # Preserve local opportunities along long-distance networks.
        count=1+int(length//2500)
        for j in range(count):
            p=g.interpolate((j+.5)/count,normalized=True)
            x,y=~GRID*(p.x,p.y)
            groups[root(i),int(x//30),int(y//30)].append((length/count,name,p,a))
    for group in groups.values():
        total=sum(t[0] for t in group)
        if total<180: continue
        length,name,p,a=max(group,key=lambda t:t[0]*(1.4 if t[1] else 1))
        yield p.x,p.y,name or 'Unnamed trail',a,min(1,total/2200+.08*min(4,len(group)-1))

def mapped():
    yield from networks(pickle.load(open(CACHE/'trails','rb')))
    for g,name,a in pickle.load(open(CACHE/'parks','rb')):
        if a>=0 and 0.000006<g.area<.01:
            p=g.representative_point()
            yield p.x,p.y,name,a,0

def screen(r,c,h,w,anchors,data):
    # Halo keeps local comparisons identical across processing boundaries.
    y,x=max(0,r-12),max(0,c-12)
    d={k:v[y:r+h+12,x:c+w+12] for k,v in data.items()}
    def mean(layer,n=7):
        return nd.uniform_filter(layer.astype('f'),n,mode='constant')
    def cap(a): return a.clip(0,1)
    wood,wild,park=d['wood'],d['wild'],d['localpark']
    natural=(wood|wild)&~(d['built']|d['lake'])
    extent=cap(mean(natural)*1.3)
    wet=mean(d['river']|d['lake'],5)>.035
    feature=mean(d['feature'],9)>.005
    mix=(mean(wood)>.07)&(mean(wild)>.07)
    pocket=(mean(d['built']|d['structure'],17)>.12)&(extent>.25)
    # One capped reward for landscape contrast, one for water or landmarks.
    interest=21*wet+24*feature
    variety=18*mix+14*pocket
    terrain=48*extent+np.minimum(interest,35)+np.minimum(variety,20)
    path=cap(mean(d['trail'])*3.5)
    unnamed=mean(d['unnamed'])>.03
    # Local infrastructure matters more than land use outside the pocket.
    pressure=cap(mean(d['road']|d['structure'],3)*.95+mean(d['major'],7)*4)
    pressure=np.maximum(pressure,mean(d['built'] & (1-wood),5)*.65)
    facilities=cap(mean(d['facility'],5)*3.5)
    quiet=95-67*pressure-28*facilities
    allowed=(d['state']>0)&(d['blocked']==0)&(d['restricted']==0)
    def result(i,j,px,py,name,mapped,a,explore,network):
        flags=[wood[i,j],wet[i,j],feature[i,j],mix[i,j],pocket[i,j],park[i,j],
               network>.5 or path[i,j]>.5,unnamed[i,j],facilities[i,j]<.1,pressure[i,j]<.25]
        bits=sum(1<<k for k,flag in enumerate(flags) if flag)
        return (round(px,6),round(py,6),name,mapped,a,round(min(100,float(explore))),round(float(quiet[i,j])),bits)
    for px,py,name,a,network in anchors:
        j,i=~GRID*(px,py)
        if not (r<=i<r+h and c<=j<c+w): continue
        i,j=int(i)-y,int(j)-x
        if not allowed[i,j]: continue
        routes=40*max(network,path[i,j])+8*unnamed[i,j]
        explore=routes+terrain[i,j]*.63+8*park[i,j]
        if explore>=34 and (network or extent[i,j]>.16 or path[i,j]>.25):
            yield result(i,j,px,py,name,1,a,explore,network)
    valid=allowed & (natural>0) & (extent>.16) & (d['structure']==0) & (d['major']==0)
    valid &= (wet|feature|mix|pocket|((park>0)&(facilities<.2)))
    valid &= (d['road']==0) & (facilities<.55)
    score=np.where(valid,.6*terrain+.4*quiet,-1)
    # One peak per neighborhood, including flat connected plateaus.
    peaks=valid & (terrain>=38) & (score==nd.maximum_filter(score,19))
    labels,_=nd.label(peaks)
    for index,region in enumerate(nd.find_objects(labels),1):
        ii,jj=np.where(labels[region]==index)
        i,j=ii[len(ii)//2]+region[0].start,jj[len(ii)//2]+region[1].start
        if not (r<=i+y<r+h and c<=j+x<c+w): continue
        px,py=GRID*(j+x+.5,i+y+.5)
        label=('Wooded park section' if park[i,j] and wood[i,j] else 'Natural park section' if park[i,j]
               else 'Waterside woodland' if wood[i,j] and wet[i,j] else 'Woodland pocket' if pocket[i,j] and wood[i,j]
               else 'Forest interior' if wood[i,j] else 'Natural area')
        yield result(i,j,px,py,label,0,0,terrain[i,j],0)

def build(target,centers):
    data={p.stem:np.load(p,mmap_mode='r') for p in CACHE.glob('*.npy')}
    anchors=defaultdict(list)
    for a in mapped():
        x,y=~GRID*a[:2]
        anchors[int(y//400),int(x//400)].append(a)
    with sqlite3.connect(target) as db:
        db.executescript('''PRAGMA user_version=1;
        DROP TABLE IF EXISTS candidates;
        CREATE TABLE candidates(x REAL,y REAL,name TEXT,mapped INTEGER,documented INTEGER,
          exploration INTEGER,seclusion INTEGER,reasons INTEGER);''')
        if centers:
            windows=[(int(y)-35,int(x)-35,70,70) for x,y in (~GRID*p for p in centers)]
        else:
            windows=[(r,c,400,400) for r in range(0,SHAPE[0],400) for c in range(0,SHAPE[1],400)]
        for r,c,h,w in windows:
            items=[a for i in range(r//400,(r+h-1)//400+1) for j in range(c//400,(c+w-1)//400+1) for a in anchors[i,j]]
            db.executemany('INSERT INTO candidates VALUES(?,?,?,?,?,?,?,?)',screen(r,c,h,w,items,data))
        # Collapse tied peaks and tile-edge repeats within 700 metres.
        seen=defaultdict(list)
        discard=[]
        for key,x,y in db.execute('SELECT rowid,x,y FROM candidates WHERE mapped=0 ORDER BY 3*exploration+2*seclusion DESC,rowid'):
            x,y=x*79,y*111
            i,j=int(x),int(y)
            if any((x-u)**2+(y-v)**2<.49 for a in range(i-1,i+2) for b in range(j-1,j+2) for u,v in seen.get((a,b),())):
                discard.append((key,))
            else: seen[i,j].append((x,y))
        db.executemany('DELETE FROM candidates WHERE rowid=?',discard)
        db.execute('CREATE INDEX vicinity ON candidates(y,x)')
        db.commit()
        db.execute('VACUUM')
        print(db.execute('SELECT mapped,count(*),sum(documented) FROM candidates GROUP BY mapped').fetchall())

if __name__=='__main__':
    build(sys.argv[1],[tuple(map(float,s.split(','))) for s in sys.argv[2:]])

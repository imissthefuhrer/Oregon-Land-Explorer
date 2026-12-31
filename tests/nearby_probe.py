"""Run from repo root with the pipeline environment after nearby_grid."""
import math
import sqlite3
from pipeline.nearby import build

SITES={'Agnes':(-124.01788,44.95355),'Grand Island':(-123.03788,45.12706),
       'Mission':(-123.04947,45.07841),'Cochran':(-123.4162,45.7056),
       'Bend':(-121.315,44.058),'Salem':(-123.035,44.94),
       'Hood':(-121.695,45.37),'Valley fields':(-122.94,45.11)}

def probe(target):
    with sqlite3.connect(target) as db:
        for n,(x,y) in SITES.items():
            rows=[]
            for a,b,title,m,d,e,q,f in db.execute('SELECT * FROM candidates WHERE y BETWEEN ? AND ? AND x BETWEEN ? AND ?',(y-.03,y+.03,x-.04,x+.04)):
                dist=math.hypot((a-x)*79,(b-y)*111)
                if dist<3: rows.append((round(.6*e+.4*q),title,round(dist,2),e,q,f,d))
            print(n,len(rows),sorted(rows,reverse=True)[:3],min(rows,key=lambda t:t[2],default=''))

if __name__=='__main__':
    target='output/nearby-probe.sqlite'
    build(target,SITES.values())
    probe(target)

"""Offline checks for route context, legend samples and search coverage."""
import json
import sqlite3
import unittest
from pathlib import Path
from pipeline.outdoor_paths import classify
from pipeline.route_context import refine

MAIN=Path("android/app/src/main")
RAW=MAIN/"res/raw"


class Cartography(unittest.TestCase):
    def test_evidence(self):
        def route(highway='path', green=False, built=True, near=True, hike=False, **tags):
            tags['highway']=highway
            return refine(classify(tags),tags,hike,green,built,near,110)
        self.assertEqual(route('footway'), 'street')
        self.assertEqual(route('footway',green=True), 'walk')
        self.assertEqual(route(green=True), 'walk')
        self.assertEqual(route(hike=True), 'walk')
        self.assertEqual(route(built=False,near=False), 'unknown')
        self.assertEqual(route(green=True,access='private'), 'restricted')
        self.assertEqual(route(green=True,motor_vehicle='yes'), 'motor')
        self.assertEqual(route(green=True,foot='yes',bicycle='designated'), 'shared')
        for kind in ('sidewalk','crossing'):
            self.assertEqual(route('footway',footway=kind,green=True,bicycle='designated',foot='yes'), 'street')
        self.assertEqual(route('pedestrian',green=True), 'street')

    def test_samples(self):
        layers=json.loads((RAW/'route_layers.json').read_text())
        roads={l['id']:l for l in json.loads((MAIN/'assets/outdoor-style.json').read_text())['layers']}
        legend=(MAIN/'java/org/oregonlandexplorer/MainActivity.kt').read_text().split('private fun showLegend()')[1].split('private fun ')[0]
        palette={'walk':'#E00089','usfs':'#E00089','shared':'#008D83','unknown':'#7545BD',
                 'restricted':'#555555','motor':'#98632E'}
        self.assertEqual(set(palette),{l['filter'][-1] for l in layers})
        for layer in layers:
            k=layer['filter'][-1]
            color=layer['paint']['line-color']
            self.assertEqual(color,'#FFFDF6' if layer['id'].endswith(('-case','-stripe')) else palette[k])
            self.assertIn(color,legend)
            self.assertNotIn('line-dasharray',layer['paint'])
        for key in ('tracks','track-center','restricted-roads','unsurfaced','roads'):
            paint=roads[key]['paint']
            self.assertNotIn('line-dasharray',paint)
            colors=paint['line-color']
            for color in colors[-2:] if isinstance(colors,list) else [colors]:
                self.assertIn(color,legend)
                self.assertNotEqual(color,palette['walk'])

    def test_boats(self):
        with sqlite3.connect(f'file:{RAW}/discovery.sqlite?mode=ro',uri=True) as db:
            counts=dict(db.execute('select kind,count(*) from spots group by kind'))
            self.assertEqual(counts['Hand carry / nonmotor'],308)
            self.assertEqual(sum(counts[k] for k in ('Boat access','Boat facility','Boating · check restrictions',
                'Dock · launch unknown','Hand carry / nonmotor','Ramp + hand carry','Trailered ramp')),1201)

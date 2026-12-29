"""Run with the optional outdoor build environment."""
import sqlite3
from pathlib import Path
import unittest

from pipeline.outdoor_paths import classify


class OutdoorTests(unittest.TestCase):
    def test_use(self):
        for tags, expected in [
            (dict(highway='track', surface='dirt', name='Trail Road'), 'road'),
            (dict(highway='track', foot='yes'), 'road'),
            (dict(highway='track', foot='designated', motor_vehicle='no'), 'walk'),
            (dict(highway='footway'), 'walk'),
            (dict(highway='path'), 'unknown'),
            (dict(highway='path', foot='yes', bicycle='designated'), 'shared'),
            (dict(highway='path', motor_vehicle='yes', foot='yes'), 'motor'),
            (dict(highway='footway', access='private'), 'restricted'),
            (dict(highway='footway', foot='no'), 'restricted'),
            (dict(highway='pedestrian', area='yes'), None),
        ]:
            with self.subTest(tags=tags):
                self.assertEqual(classify(tags), expected)

    def test_index(self):
        raw=Path('android/app/src/main/res/raw')
        with sqlite3.connect(f'file:{raw}/discovery.sqlite?mode=ro',uri=True) as db:
            self.assertEqual(db.execute('pragma integrity_check').fetchone(),('ok',))
            for name in ('Table Rock','Rooster Rock','Chicken Rock'):
                self.assertTrue(db.execute("""select 1 from spots where name=? and county='Clackamas'
                    and kind='Summit' and z<=10""",(name,)).fetchone())
            for query,name,kind in [
                ('kayak','Port of Bandon Paddle Launch','Hand carry / nonmotor'),
                ('molalla','Molalla River State Park','Trailered ramp'),
                ('riverview','Riverview Park','Ramp + hand carry'),
                ('garibaldi','Port of Garibaldi Guest Dock','Dock · launch unknown'),
                ('pixie','Pixie Park','Boating · check restrictions'),
            ]:
                self.assertTrue(db.execute("""select 1 from words join spots on docid=spots.rowid
                    where words match ? and name=? and kind=?""",(query,name,kind)).fetchone(),name)

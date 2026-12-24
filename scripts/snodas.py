"""Publish the original Oregon cells in the Android offline file format."""
import datetime as dt
import gzip
import pathlib
import struct
import tarfile
import urllib.request

day = dt.datetime.now(dt.timezone.utc).date()
url = day.strftime("https://noaadata.apps.nsidc.org/NOAA/G02158/masked/%Y/%m_%b/SNODAS_%Y%m%d.tar")
prefix = day.strftime("us_ssmv11036tS__T0001TTNATS%Y%m%d05HP001.")
with urllib.request.urlopen(url, timeout=90) as response, tarfile.open(fileobj=response, mode="r|") as tar:
    checked = False
    for item in tar:
        if item.name == prefix+"txt.gz":
            meta = dict(line.split(": ",1) for line in gzip.decompress(tar.extractfile(item).read()).decode().splitlines() if ": " in line)
            assert meta["Data units"].strip()=="Meters / 1000.000000"
            assert float(meta["No data value"])==-9999
            assert [int(meta[k]) for k in ("Number of rows","Number of columns","Start year","Start month","Start day","Start hour")]==[3351,6935,day.year,day.month,day.day,6]
            assert abs(float(meta["Minimum x-axis coordinate"])+124.733333333)<1e-7
            assert abs(float(meta["Maximum y-axis coordinate"])-52.875)<1e-7
            checked = True
        if item.name == prefix+"dat.gz":
            assert checked
            with gzip.GzipFile(fileobj=tar.extractfile(item)) as grid, gzip.GzipFile("oregon-v1.gz","wb",mtime=0) as out:
                out.write(struct.pack(">q",(day-dt.date(1970,1,1)).days))
                valid = 0
                for y in range(3351):
                    row = grid.read(13870)
                    assert len(row)==13870
                    if 780<=y<1320:
                        cells = struct.unpack(">990h",row[:1980])
                        assert all(v==-9999 or v>=0 for v in cells)
                        valid += sum(v>=0 for v in cells)
                        out.write(row[:1980])
                assert not grid.read(1) and valid>300000
            break
    else:
        raise ValueError("Missing depth grid")
print(day, pathlib.Path("oregon-v1.gz").stat().st_size)

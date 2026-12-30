import gzip, os, struct, sys
from pathlib import Path
import osmium

rings = []
for item in osmium.FileProcessor(sys.argv[1]).with_locations('flex_mem'):
    if not item.is_way() or item.tags.get('building') in (None,'no'):
        continue
    if not 4 <= len(item.nodes) <= 2000 or not item.is_closed() or not all(n.location.valid() for n in item.nodes):
        continue
    ring = [(round(n.lat*100000), round(n.lon*100000)) for n in item.nodes]
    ys, xs = zip(*ring)
    if not (3770000 <= min(ys) <= max(ys) <= 3783500 and -12252000 <= min(xs) <= max(xs) <= -12235000):
        continue
    values = [min(ys), max(ys), min(xs), max(xs)] + [v for p in ring for v in p]
    rings.append(struct.pack('>H'+'i'*len(values),len(ring),*values))
out = Path(sys.argv[2])
out.write_bytes(gzip.compress(struct.pack('>i',len(rings))+b''.join(rings),mtime=0))
assert len(rings) > 1000
print(len(rings),out.stat().st_size)

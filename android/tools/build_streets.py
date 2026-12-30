"""Build the bundled street areas from local OpenStreetMap extracts, offline.

Requires Python 3.11 and pyosmium 4.4. This is a maintainer tool. The application and
Gradle use the prebuilt assets and never need these dependencies or source extracts.
OSM-derived street files and the coverage index: © OpenStreetMap contributors, ODbL 1.0.
Data files are ordinary gzip streams. See StreetMap.readPacked for the matching reader.
"""
import argparse
from collections import Counter
import gzip
import hashlib
import marshal
import math
from pathlib import Path
import struct
import tempfile
import time

import osmium

ROOT = Path(__file__).resolve().parent
AREAS = {t[0]: t[1:] for t in (line.split("|") for line in
         (ROOT / "metro-centers.txt").read_text(encoding="utf-8-sig").splitlines() if line.strip())}
KEYS = set("""highway maxspeed area access motorcar motor_vehicle vehicle bicycle foot
    oneway oneway:bicycle oneway:foot oneway:motor_vehicle oneway:motorcar
    junction cycleway cycleway:left cycleway:right cycleway:both bicycle_road
    surface smoothness tracktype motorroad sidewalk segregated
    foot:forward foot:backward bicycle:forward bicycle:backward motorcar:forward motorcar:backward
    motor_vehicle:forward motor_vehicle:backward""".split())
HIGHWAYS = set("""motorway trunk primary secondary tertiary unclassified residential service
    living_street road path track pedestrian cycleway footway steps bridleway corridor""".split())
REGIONAL = {
    "Rome": "europe/italy/centro", "Florence": "europe/italy/centro",
    "Milan": "europe/italy/nord-ovest", "Bologna": "europe/italy/nord-est",
    "Venice": "europe/italy/nord-est", "Naples": "europe/italy/sud",
    "Wellington": "australia-oceania/new-zealand", "Christchurch": "australia-oceania/new-zealand",
    "Taipei": "asia/taiwan",
}
TENNESSEE = {
    "BristolTN", "Chattanooga", "Clarksville", "Cookeville", "Crossville", "FranklinTN",
    "JacksonTN", "JohnsonCity", "Kingsport", "Knoxville", "Memphis", "Murfreesboro",
    "Nashville", "PigeonForge",
}
# Keep individual regions inside a bounded working set on Android 8 devices.
MAX_EDGES = 265000
HALF_KM = 18
STEP = 250


def source(area):
    if area in TENNESSEE:
        return "https://download.geofabrik.de/north-america/us/tennessee-261229.osm.pbf"
    if area in REGIONAL:
        return f"https://download.geofabrik.de/{REGIONAL[area]}-latest.osm.pbf"
    return f"https://download.bbbike.org/osm/bbbike/{area}/{area}.osm.pbf"


def var(out, n):
    assert 0 <= n < (1 << 31)
    while n >= 128:
        out.append((n & 127) | 128)
        n >>= 7
    out.append(n)


def delta(out, n):
    var(out, (n << 1) ^ (n >> 31))


def text(out, word):
    encoded = word.encode("utf-8")
    var(out, len(encoded))
    out.extend(encoded)


def features(tags):
    kind = {"stop": 1, "traffic_signals": 2, "give_way": 3}.get(tags.get("highway"), 0)
    if not kind and tags.get("traffic_calming", "no") != "no":
        kind = 4
    blocked = 0
    if tags.get("barrier") in {"bollard", "cycle_barrier", "stile", "block", "bus_trap",
                                 "sump_buster", "jersey_barrier", "kissing_gate"}:
        blocked |= 4
    if tags.get("barrier") in {"stile", "kissing_gate"}:
        blocked |= 2
    for bit, keys in ((1, ["foot", "access"]), (2, ["bicycle", "vehicle", "access"]),
                      (4, ["motorcar", "motor_vehicle", "vehicle", "access"])):
        access = next((tags[k] for k in keys if k in tags), None)
        if access in {"no", "private", "agricultural", "forestry", "dismount"}:
            blocked |= bit
        elif access in {"yes", "designated", "permissive"}:
            blocked &= ~bit
    return kind | (blocked << 3)


def read_ways(path, center_y, center_x, stash):
    # Buffer just the selected ways on disk. Dense regions use a smaller square.
    costs = Counter()
    controls = {}
    m_y = 111195 / 100000
    m_x = m_y * math.cos(math.radians(center_y))
    cy, cx = round(center_y * 100000), round(center_x * 100000)
    scale_y, scale_x = m_y / STEP, m_x / STEP
    max_cell = HALF_KM * 1000 // STEP
    y_limit = max_cell / scale_y + 1
    x_limit = max_cell / scale_x + 1
    reader = osmium.FileProcessor(str(path)).with_locations("sparse_mem_array").with_filter(
        osmium.filter.KeyFilter("highway", "traffic_calming", "barrier"))
    for obj in reader:
        if obj.is_node():
            if not obj.location.valid() or abs(obj.location.y / 100 - cy) > y_limit or abs(obj.location.x / 100 - cx) > x_limit:
                continue
            flag = features(dict(obj.tags))
            if flag:
                controls[obj.id] = flag
            continue
        if not obj.is_way():
            continue
        road = obj.tags.get("highway")
        if not road or road.removesuffix("_link") not in HIGHWAYS or obj.tags.get("area") == "yes":
            continue
        work = []
        part = []
        for n in obj.nodes:
            if not n.location.valid():
                part = []
                continue
            y = round(n.location.y / 100)
            x = round(n.location.x / 100)
            if abs(y-cy) > y_limit or abs(x-cx) > x_limit:
                part = []
                continue
            shell = int(max(abs(y-cy) * scale_y, abs(x-cx) * scale_x))
            if not part:
                work.append(part)
            elif part[-1][0] == n.ref:
                continue
            else:
                costs[max(shell, part[-1][-1])] += 1
            part.append((n.ref, y, x, shell))
        fragments = [a for a in work if len(a) >= 2]
        if fragments:
            tags = tuple(sorted((k, v[:96]) for k, v in obj.tags if k in KEYS))
            name = (obj.tags.get('name') or obj.tags.get('ref') or "")[:110]
            marshal.dump((tags, name, fragments), stash, 2)
    total = 0
    radius = 0
    while radius < max_cell and total + costs[radius] <= MAX_EDGES:
        total += costs[radius]
        radius += 1
    if total < 500:
        raise ValueError(f"Check extract bounds: {total} edges")
    stash.seek(0)
    return radius, controls


def pack(stash, radius, controls):
    nodes, properties, labels = {}, {}, {"": 0}
    ways = bytearray()
    vertices = bytearray()
    last_y = last_x = count = edge_count = 0

    def add(tags, name, section):
        nonlocal count, edge_count
        if len(section) < 2:
            return
        var(ways, properties.setdefault(tags, len(properties)))
        var(ways, labels.setdefault(name, len(labels)))
        var(ways, len(section))
        last = 0
        for node in section:
            delta(ways, node - last)
            last = node
        count += 1
        edge_count += len(section) - 1

    while True:
        try:
            tags, name, fragments = marshal.load(stash)
        except EOFError:
            break
        for fragment in fragments:
            line = []
            for ref, y, x, level in fragment:
                if level >= radius:
                    add(tags, name, line)
                    line = []
                    continue
                if ref not in nodes:
                    nodes[ref] = len(nodes)
                    delta(vertices, y - last_y)
                    delta(vertices, x - last_x)
                    vertices.append(controls.get(ref, 0))
                    last_y, last_x = y, x
                line.append(nodes[ref])
            add(tags, name, line)
    assert edge_count <= MAX_EDGES
    body = bytearray(struct.pack(">4sIIII", b"MBS3", len(nodes), count, len(properties), len(labels)))
    for values in properties:
        var(body, len(values))
        for k, v in values:
            text(body, k)
            text(body, v)
    for name in labels:
        text(body, name)
    body.extend(vertices)
    body.extend(ways)
    return gzip.compress(body, compresslevel=7, mtime=0), len(nodes), edge_count


def build(folder, out, area):
    url = source(area)
    path = folder / url.split("/")[-1]
    output = out / (area + ".mbz")
    title, country, lat, lon = AREAS[area]
    y, x = float(lat), float(lon)
    reader = osmium.io.Reader(str(path))
    stamp = reader.header().get("osmosis_replication_timestamp")[:10]
    reader.close()
    with tempfile.TemporaryFile() as temp:
        radius, controls = read_ways(path, y, x, temp)
        blob, size, edges = pack(temp, radius, controls)
    output.write_bytes(blob)
    with path.open("rb") as f:
        digest = hashlib.file_digest(f, "sha256").hexdigest()
    props = [area, title, country, lat, lon, radius * STEP, size, edges,
             stamp, hashlib.sha256(blob).hexdigest(), url, digest]
    if area in TENNESSEE:
        props.append("Tennessee")
    (out / (area + ".tsv")).write_text("\t".join(map(str, props)) + "\n", encoding="utf8")
    return title, size, edges, radius * STEP, len(blob)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("folder", type=Path)
    ap.add_argument("out", type=Path)
    ap.add_argument("areas", nargs="*")
    ap.add_argument("--force", action="store_true")
    args = ap.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    for region in args.areas or AREAS:
        if (args.out / (region + ".tsv")).exists() and not args.force:
            continue
        if not (args.folder / source(region).split("/")[-1]).exists():
            continue
        t = time.monotonic()
        print("Packing", region, flush=True)
        print(*build(args.folder, args.out, region), round(time.monotonic() - t, 2), flush=True)


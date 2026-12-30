"""Build the offline assets. Usage: python tools/build_world.py <scratch-directory>

Requires numpy, shapely>=2.1 and pyshp>=3. Input files are cached for repeat builds.
Sources: Natural Earth 1:10m, public domain. City data adapted from GeoNames,
https://www.geonames.org/ (CC BY 4.0, https://creativecommons.org/licenses/by/4.0/).
"""
import argparse
from collections import defaultdict
import gzip
import hashlib
from pathlib import Path
from struct import pack
from urllib.request import urlretrieve
from zipfile import ZipFile
import zlib

import numpy as np
import shapefile
import shapely
from shapely.geometry import shape

OUTPUT = Path(__file__).resolve().parents[1] / 'app/src/main/assets'
SOURCES = {
    name: f'https://naturalearth.s3.amazonaws.com/10m_{theme}/ne_10m_{name}.zip'
    for theme, names in [
        ('physical', ['lakes', 'rivers_lake_centerlines']),
        ('cultural', ['admin_0_countries', 'admin_1_states_provinces', 'admin_1_states_provinces_lines',
                      'urban_areas', 'roads'])
    ] for name in names
}
for name in ('cities5000.zip', 'cities1000.zip', 'admin1CodesASCII.txt'):
    SOURCES[name] = f'https://download.geonames.org/export/dump/{name}'
# Fixed-point tile coordinates keep adequate detail when zooming into the last level.
UNITS = 1 << 20
LEVELS = [(0, 2), (3, 4), (5, 7), (8, 13)]


def features(name, fields=()):
    with shapefile.Reader(str(cache / (name + '.zip'))) as reader:
        if fields:
            for feature in reader.iterShapeRecords(fields=list(fields)):
                yield feature.shape, feature.record
        else:
            for item in reader.iterShapes():
                yield item, None


def places():
    countries = []
    names = {}
    populations = {}
    for _, item in features('admin_0_countries', ('NAME_EN', 'ISO_A2_EH', 'LABEL_X', 'LABEL_Y', 'MIN_LABEL', 'LABELRANK', 'POP_EST')):
        name, code = item.NAME_EN, item.ISO_A2_EH
        # Some dependencies and disputed areas share their parent country's code.
        if code != '-99' and item.POP_EST > populations.get(code, -1):
            populations[code] = item.POP_EST
            names[code] = name
        if -90 <= item.LABEL_Y <= 90 and -180 <= item.LABEL_X <= 180:
            countries.append((item.LABELRANK, name, code, item.LABEL_Y, item.LABEL_X, item.MIN_LABEL))
    divisions = {}
    with (cache / 'admin1CodesASCII.txt').open(encoding='utf8') as admin:
        for line in admin:
            code, name, _, _ = line.rstrip('\n').split('\t')
            divisions[code] = name
    regions = []
    aliases = {}
    fields = ('name', 'name_en', 'iso_a2', 'iso_3166_2', 'gn_a1_code',
              'latitude', 'longitude', 'min_label', 'labelrank', 'type_en')
    for _, item in features('admin_1_states_provinces', fields):
        code = item.iso_a2
        if code not in names or not item.name or not (-90 <= item.latitude <= 90 and -180 <= item.longitude <= 180):
            continue
        name = item.name_en or item.name
        short = item.iso_3166_2.partition('-')[2]
        if item.gn_a1_code and item.gn_a1_code != '-99':
            aliases[item.gn_a1_code] = (name, short)
        regions.append((item.labelrank, name, item.name, code, item.latitude, item.longitude,
                        max(4, min(8, round(item.min_label))), short, item.type_en))
    cities = {}
    for dataset in ('cities5000', 'cities1000'):
        with ZipFile(cache / f'{dataset}.zip') as z, z.open(f'{dataset}.txt') as entries:
            for row in entries:
                cells = row.decode('utf8').rstrip('\n').split('\t')
                code = cells[8]
                if dataset == 'cities1000' and code != 'US' and cells[0] not in cities:
                    continue
                name, alternate = cells[1:3]
                pop = int(cells[14])
                capital = cells[7] == 'PPLC'
                zoom = 4 if pop >= 4000000 else 5 if capital or pop >= 1000000 else (
                    6 if pop >= 300000 else 7 if pop >= 100000 else 8 if pop >= 45000 else
                    9 if pop >= 15000 else 10 if pop >= 5000 else 11)
                key = code + '.' + cells[10]
                division, short = aliases.get(key, (divisions.get(key, ''), cells[10] if code == 'US' else ''))
                cities[cells[0]] = (pop + capital * 500000, name, alternate, code,
                                    cells[4], cells[5], zoom, division, short)
    rows = []
    for _, name, code, lat, lon, zoom in sorted(countries):
        rows.append(('C', name, '', code, name, lat, lon, max(1, round(zoom))))
    for _, name, alternate, code, lat, lon, zoom, short, kind in sorted(regions):
        rows.append(('R', name, alternate if alternate != name else '', code, names[code], lat, lon, zoom,
                     '', short, kind))
    for _, name, alternate, code, lat, lon, zoom, division, short in sorted(cities.values(), reverse=True):
        rows.append(('P', name, alternate if alternate != name else '', code, names.get(code, code), lat, lon,
                     zoom, division, short))
    data = ''.join('\t'.join(map(str, row)) + '\n' for row in rows)
    (OUTPUT / 'places.mbz').write_bytes(gzip.compress(data.encode('utf-8'), mtime=0))
    print(len(countries), 'countries and territories,', len(regions), 'regions,', len(cities), 'cities and towns')


def roads():
    for item, record in features('roads', ('type', 'featurecla')):
        if record.featurecla == 'Ferry' or record.type.startswith('Ferry'):
            continue
        kind = {'Major Highway': 90, 'Secondary Highway': 65, 'Beltway': 70, 'Bypass': 65, 'Track': 20}.get(record.type, 45)
        yield item, kind


def gaps(coords, links, components):
    # Natural Earth intentionally breaks many roads at city limits. Allow short,
    # distinctly marked connector segments only on land. Never infer intersections at
    # unrelated crossings, connect across a national border, or create ferry routes.
    degree = np.bincount(np.asarray(list(links)).ravel(), minlength=len(coords))
    ids = np.flatnonzero(degree == 1)
    ends = coords[ids] / 100000.0
    x, y = ends.T
    tree = shapely.STRtree(shapely.points(ends))
    i, j = tree.query(shapely.box(x - .055, y - .32, x + .055, y + .32))
    candidates = (i < j) & (components[ids[i]] != components[ids[j]])
    i, j = i[candidates], j[candidates]
    d = np.hypot((x[i] - x[j]) * 111, (y[i] - y[j]) * 111 * np.cos(np.radians(x[i])))
    near = d <= 5.0
    i, j, d = i[near], j[near], d[near]
    lines = shapely.linestrings(np.stack((ends[i, ::-1], ends[j, ::-1]), axis=1))

    def index(name):
        return shapely.STRtree([part for item, _ in features(name) if item.points
                               for part in parts(shape(item.__geo_interface__))])
    land = index('admin_0_countries')
    water = index('lakes')
    cities = index('urban_areas')
    found = 0
    for slot in np.argsort(d):
        line = lines[slot]
        if d[slot] > 1.6 and not cities.query(line, predicate='intersects').size:
            continue
        if not land.query(line, predicate='within').size or water.query(line, predicate='intersects').size:
            continue
        # Reserved speed identifies a gap in the route editor and on the map.
        links[int(ids[i[slot]]), int(ids[j[slot]])] = 25
        found += 1
    print(found, 'estimated joins across missing road sections')


def graph():
    # Build the road network from its actual vertices before considering marked gaps.
    nodes = {}
    links = {}
    for item, speed in roads():
        breaks = list(item.parts) + [len(item.points)]
        for a, b in zip(breaks, breaks[1:]):
            prev = None
            for lon, lat in item.points[a:b]:
                key = round(lat * 100000), round(lon * 100000)
                index = nodes.setdefault(key, len(nodes))
                if prev is not None and index != prev:
                    link = (min(index, prev), max(index, prev))
                    links[link] = max(speed, links.get(link, 0))
                prev = index
    # Precompute connectivity and adjacency so phones can load the graph directly
    # into compact arrays. Each arc packs a speed estimate and a 24-bit node id.
    count = len(nodes)
    assert count < 1 << 24
    parents = list(range(count))
    def find(node):
        while parents[node] != node:
            parents[node] = parents[parents[node]]
            node = parents[node]
        return node
    for a, b in links:
        parents[find(a)] = find(b)
    components = np.array([find(i) for i in range(count)], dtype='>i4')
    coords = np.array(list(nodes), dtype='>i4')
    gaps(coords, links, components)
    for a, b in links:
        if links[(a, b)] == 25:
            parents[find(a)] = find(b)
    components = np.array([find(i) for i in range(count)], dtype='>i4')
    endpoints = np.asarray(list(links), dtype=np.int32)
    src = np.concatenate((endpoints[:, 0], endpoints[:, 1]))
    dst = np.concatenate((endpoints[:, 1], endpoints[:, 0]))
    speeds = np.tile(np.fromiter(links.values(), dtype=np.int32), 2)
    offsets = np.r_[0, np.bincount(src, minlength=count).cumsum()].astype('>i4')
    arcs = ((speeds << 24) | dst)[np.argsort(src, kind='stable')].astype('>i4')
    with gzip.GzipFile(OUTPUT / 'roads.mbz', 'wb', mtime=0) as out:
        out.write(pack('>4sII', b'MBR2', count, len(arcs)))
        for array in (coords, components, offsets, arcs):
            out.write(array.tobytes())
    print(len(nodes), 'nodes and', len(links), 'links')


def project(coords):
    lon, lat = coords.T
    lat = np.radians(np.clip(lat, -85.05112878, 85.05112878))
    return np.column_stack(((lon + 180) / 360, (1 - np.arcsinh(np.tan(lat)) / np.pi) / 2))


def parts(g):
    if g.geom_type in ('Polygon', 'LineString'):
        yield g
    elif hasattr(g, 'geoms'):
        for part in g.geoms:
            yield from parts(part)


def append_feature(tiles, g, layer, z):
    size = 1 << z
    padding = 0.025 / size
    def add(piece, x, y, width):
        if piece.is_empty:
            return
        if width > 1:
            half = width // 2
            west, north, east, south = piece.bounds
            for left in (x, x + half):
                for top in (y, y + half):
                    x1, y1 = left / size - padding, top / size - padding
                    x2, y2 = (left + half) / size + padding, (top + half) / size + padding
                    if west > x2 or east < x1 or north > y2 or south < y1:
                        continue
                    child = piece if west >= x1 and north >= y1 and east <= x2 and south <= y2 else (
                        shapely.clip_by_rect(piece, x1, y1, x2, y2))
                    add(child, left, top, half)
            return
        key = z << 20 | x << 10 | y
        origin = np.array([x, y], dtype=float)
        for part in parts(piece):
            paths = [part.exterior, *part.interiors] if part.geom_type == 'Polygon' else [part]
            target = tiles[key]
            target.extend(pack('>BH', layer, len(paths)))
            for path in paths:
                points = np.rint((np.asarray(path.coords) * size - origin) * UNITS).astype('>i4')
                target.extend(pack('>I', len(points)))
                target.extend(points.tobytes())
    # Skip the recursion for features entirely inside one tile, common for roads.
    x0, y0, x1, y1 = g.bounds
    x, y = int((x0 - padding) * size), int((y0 - padding) * size)
    if 0 <= x < size and 0 <= y < size and int((x1 + padding) * size) == x and int((y1 + padding) * size) == y:
        add(g, x, y, 1)
    else:
        add(g, 0, 0, size)


def atlas():
    tiles = defaultdict(bytearray)
    # Render in layer order. Land boundaries are traced before clipping so
    # artificial tile edges never receive an outline.
    for source, layer, min_level in [
        ('admin_0_countries', 0, 0),
        ('urban_areas', 1, 5),
        ('lakes', 2, 0),
        ('rivers_lake_centerlines', 3, 3),
        ('admin_1_states_provinces_lines', 4, 3),
        ('admin_0_countries', 5, 0),
        ('roads', 6, 5)
    ]:
        print('Projecting', source, layer, flush=True)
        for item, speed in roads() if source == 'roads' else features(source):
            if not item.points:
                continue
            geometry = shapely.transform(shape(item.__geo_interface__), project)
            if layer == 5:
                geometry = geometry.boundary
            if geometry.is_empty:
                continue
            for z, last in LEVELS:
                if z < min_level or (source == 'roads' and z == 5 and speed < 65):
                    continue
                tolerance = 0.43 / (256 << last)
                if layer == 1 and z == 5:
                    tolerance *= 2.5
                simplified = shapely.simplify(geometry, tolerance, preserve_topology=False)
                if not simplified.is_empty:
                    append_feature(tiles, simplified, 7 if speed and speed >= 65 else layer, z)
    compressed = {k: zlib.compress(v, 7) for k, v in sorted(tiles.items())}
    with (OUTPUT / 'world.atlas').open('wb') as out:
        out.write(pack('>4sI', b'MBA1', len(compressed)))
        offset = 8 + len(compressed) * 12
        for key, data in compressed.items():
            out.write(pack('>III', key, offset, len(data)))
            offset += len(data)
        for data in compressed.values():
            out.write(data)
        print(len(compressed), 'tiles,', out.tell(), 'bytes, max uncompressed', max(map(len, tiles.values())))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('cache', type=Path)
    parser.add_argument('--only', choices=['places', 'graph', 'atlas'])
    args = parser.parse_args()
    cache = args.cache.resolve()
    cache.mkdir(exist_ok=True, parents=True)
    OUTPUT.mkdir(exist_ok=True, parents=True)
    place_sources = {'admin_0_countries', 'admin_1_states_provinces', 'cities5000.zip',
                     'cities1000.zip', 'admin1CodesASCII.txt'}
    graph_sources = {'admin_0_countries', 'lakes', 'urban_areas', 'roads'}
    atlas_sources = set(SOURCES) - (place_sources - {'admin_0_countries'})
    for name in {'places': place_sources, 'graph': graph_sources, 'atlas': atlas_sources}.get(args.only, SOURCES):
        url = SOURCES[name]
        dest = cache / (name if Path(name).suffix else name + '.zip')
        if not dest.exists():
            urlretrieve(url, dest)
        print(hashlib.sha256(dest.read_bytes()).hexdigest(), name, flush=True)
    for step in (places, graph, atlas):
        if not args.only or args.only == step.__name__:
            step()

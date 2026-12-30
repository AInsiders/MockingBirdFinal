"""Build a visual road overlay from a local OpenStreetMap PBF extract.

Use build_streets.py for named streets, paths and turn-by-turn routing data.
Road geometry © OpenStreetMap contributors, ODbL 1.0.
"""
from argparse import ArgumentParser
from collections import defaultdict
from pathlib import Path
from struct import pack
import zlib

import numpy as np
import osmium
import shapely

from build_world import append_feature, project


ARTERIALS = {"motorway", "trunk", "primary"}
REGIONAL = {"secondary", "tertiary", "unclassified"}
ZOOM = 10


def build(source, output):
    tiles = defaultdict(bytearray)
    reader = (osmium.FileProcessor(str(source)).with_locations("sparse_mem_array")
              .with_filter(osmium.filter.EntityFilter(osmium.osm.WAY))
              .with_filter(osmium.filter.KeyFilter("highway")))
    highways = ARTERIALS | REGIONAL
    ways = 0
    for way in reader:
        road = way.tags.get("highway", "").removesuffix("_link")
        if road not in highways or way.tags.get("area") == "yes":
            continue
        # A state extract can omit some nodes along its edge. Break at those gaps.
        parts = [[]]
        for node in way.nodes:
            if node.location.valid():
                parts[-1].append((node.lon, node.lat))
            elif parts[-1]:
                parts.append([])
        for part in parts:
            if len(part) < 2:
                continue
            geometry = shapely.LineString(project(np.asarray(part)))
            geometry = shapely.simplify(geometry, 0.4 / (256 << 13))
            append_feature(tiles, geometry, 7 if road in ARTERIALS else 6, ZOOM)
            ways += 1
    if not tiles:
        raise ValueError("No road geometry in extract")
    compressed = {key: zlib.compress(block, 7) for key, block in sorted(tiles.items())}
    with output.open("wb") as out:
        out.write(pack(">4sI", b"MBA1", len(compressed)))
        offset = 8 + len(compressed) * 12
        for key, data in compressed.items():
            out.write(pack(">III", key, offset, len(data)))
            offset += len(data)
        for data in compressed.values():
            out.write(data)
    print(ways, "road sections,", len(tiles), "tiles,", output.stat().st_size, "bytes")


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    build(args.source, args.output)

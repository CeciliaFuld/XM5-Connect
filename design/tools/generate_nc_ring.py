"""Build the two inner cushion rings in the normalized space of mockup/stage.js."""
import json
import math
from pathlib import Path
import struct


def build():
    vertices = []
    indices = []
    around, across = 128, 12
    for side in (-1, 1):
        # Each cushion leans outwards. Fit the ring to the inner lip, in the
        # same model space used by both renderers after the 90 degree turn.
        tilt = -side * math.radians(29.3 if side > 0 else 30)
        cos_t, sin_t = math.cos(tilt), math.sin(tilt)
        start = len(vertices)
        for i in range(around):
            u = math.tau * i / around
            for j in range(across):
                v = math.tau * j / across
                radius = .199 + .005 * math.sin(v)
                x = side * .404 + .005 * math.cos(v)
                y = -.156 + 1.34 * radius * math.cos(u)
                vertices.append((x * cos_t - y * sin_t, x * sin_t + y * cos_t,
                                 -.004 + radius * math.sin(u)))
                a = start + i * across
                b = start + ((i + 1) % around) * across
                k = (j + 1) % across
                indices.extend((a+j, a+k, b+j, b+j, a+k, b+k))

    positions = b"".join(struct.pack("<3f", *p) for p in vertices)
    triangles = struct.pack(f"<{len(indices)}H", *indices)
    data = positions + triangles
    doc = {
        "asset": {"version": "2.0"},
        "extensionsUsed": ["KHR_materials_unlit"],
        "scene": 0, "scenes": [{"nodes": [0]}], "nodes": [{"mesh": 0}],
        "meshes": [{"primitives": [{"attributes": {"POSITION": 0}, "indices": 1, "material": 0}]}],
        "materials": [{"name": "nc-ring", "extensions": {"KHR_materials_unlit": {}},
                       "alphaMode": "BLEND", "pbrMetallicRoughness": {"baseColorFactor": [1, 1, 1, .6]}}],
        "buffers": [{"byteLength": len(data)}],
        "bufferViews": [{"buffer": 0, "byteLength": len(positions)},
                        {"buffer": 0, "byteOffset": len(positions), "byteLength": len(triangles)}],
        "accessors": [{"bufferView": 0, "componentType": 5126, "count": len(vertices), "type": "VEC3",
                       "min": list(map(min, zip(*vertices))), "max": list(map(max, zip(*vertices)))},
                      {"bufferView": 1, "componentType": 5123, "count": len(indices), "type": "SCALAR"}],
    }
    chunk = json.dumps(doc, separators=(",", ":")).encode()
    chunk += b" " * (-len(chunk) % 4)
    return (struct.pack("<4sIII4s", b"glTF", 2, 28 + len(chunk) + len(data), len(chunk), b"JSON")
            + chunk + struct.pack("<I4s", len(data), b"BIN\x00") + data)


if __name__ == "__main__":
    (Path(__file__).resolve().parents[1] / "assets/nc-ring.glb").write_bytes(build())

// WH-1000XM5 by Angelica_Andreasson (CC-BY 4.0). Run from design/tools:
// node optimize_model.mjs ../mockup/models/a_angelica.glb ../assets/wh1000xm5.glb
// Meshoptimizer runs offline. Filament and Qt Quick 3D get ordinary float attributes.
import { resolve } from 'node:path';
import { NodeIO } from '@gltf-transform/core';
import { ALL_EXTENSIONS } from '@gltf-transform/extensions';
import { compactPrimitive, dedup, joinPrimitives, listTextureSlots, prune, weld } from '@gltf-transform/functions';
import { MeshoptSimplifier } from 'meshoptimizer';
import sharp from 'sharp';

const [, , input, output] = process.argv;
if (!input || !output || resolve(input).toLowerCase() === resolve(output).toLowerCase()) {
  throw new Error('Usage: node optimize_model.mjs <original.glb> <separate-output.glb>');
}
const io = new NodeIO().registerExtensions(ALL_EXTENSIONS);
const doc = await io.read(input);
const root = doc.getRoot();
await MeshoptSimplifier.ready;

// Budgets per part, shared proportionally by its material groups. Keep the original
// indices on the lamps and decals. The error limit can override a triangle budget.
const TARGETS = {
  'Cube_2': 6800, 'Jack_19': 1800, 'Cube.002_3': 2000, 'Cube.003_4': 1600,
  'Inner cup 1_17': 9000, 'Inner cup 2_18': 9800,
  'Slider_33': 2600, 'Slider2_34': 4900, 'Hinges?_9': 4800,
  'Headband_7': 5200, 'Headband cushion_8': 3800, 'ear puff_5': 4400, 'ear puff.001_6': 4400,
  'Mesh 2_23': 560, 'Mesh_22': 520, 'Button 1_0': 650, 'Button 2_1': 850,
};
// The two shells face opposite ways along local Z. Only simplify their back plates.
const OUTWARD_Z = { 'outer cup 1_24': 1, 'Outer cup 2_25': -1 };
const tris = p => p.getIndices().getCount() / 3;
const count = prims => prims.reduce((sum, p) => sum + tris(p), 0);
const total = () => count(root.listMeshes().flatMap(mesh => mesh.listPrimitives()));
console.log('Input triangles:', total());

// The shell's normal map uses 127 and 128 in R/G. Save it before prune()
// folds near-solid textures into factors, or we lose the matte finish.
const shell = root.listMaterials().find(m => m.getName() === 'White_matte_plastic_2.0');
const grain = shell.getNormalTexture().getImage();
await doc.transform(prune());
// TEXCOORD_2 is identical to TEXCOORD_0 on every shell primitive in this export.
const grainMap = doc.createTexture().setImage(grain).setMimeType('image/png');
shell.setNormalTexture(grainMap);
shell.getNormalTextureInfo().setTexCoord(0);

// Sketchfab split the USB-C shield across two meshes at the index limit.
// Rejoin before welding so the two halves cannot diverge along the cut.
const shield = root.listNodes().find(node => node.getName() === 'Cube_2');
if (shield?.listChildren().length !== 2) {
  throw new Error('Expected the original WH-1000XM5 GLB with a two-part USB-C shield.');
}
const [first, second] = shield.listChildren();
const shieldMesh = first.getMesh();
const [metal] = shieldMesh.listPrimitives();
const joined = joinPrimitives([metal, ...second.getMesh().listPrimitives()]);
shieldMesh.removePrimitive(metal).addPrimitive(joined);
second.dispose();
// Drop UVs and tangents left over from textures folded into material factors.
await doc.transform(prune({ keepSolidTextures: true }));

// Sketchfab duplicates smooth vertices with tiny UV and tangent roundoff.
// Snap only matching attributes before the exact weld. Preserve split normals,
// real UV seams and handedness.
for (const mesh of root.listMeshes()) {
  for (const prim of mesh.listPrimitives()) {
    const uv = prim.getAttribute('TEXCOORD_0')?.getArray();
    if (!uv) continue;
    const tangent = prim.getAttribute('TANGENT')?.getArray();
    // The shell grain perturbs normals by less than 0.32 degrees, so small
    // tangent differences on that material have negligible shading impact.
    const tolerance = prim.getMaterial() === shell ? 0.03 : 1e-6;
    const refs = MeshoptSimplifier.generatePositionRemap(prim.getAttribute('POSITION').getArray(), 3);
    for (let i = 0; i < refs.length; i++) {
      const other = refs[i];
      if (i === other) continue;
      const a = 2 * i, b = 2 * other;
      if (Math.abs(uv[a] - uv[b]) > 1e-6 || Math.abs(uv[a + 1] - uv[b + 1]) > 1e-6) continue;
      uv[a] = uv[b];
      uv[a + 1] = uv[b + 1];
      if (tangent) {
        const ref = tangent.subarray(4 * other, 4 * other + 4);
        if (ref.every((value, j) => Math.abs(value - tangent[4 * i + j]) < tolerance)) {
          tangent.set(ref, 4 * i);
        }
      }
    }
  }
}
await doc.transform(weld());

function simplify(prim, name, target) {
  const positions = prim.getAttribute('POSITION').getArray();
  const normals = prim.getAttribute('NORMAL').getArray();
  const indices = new Uint32Array(prim.getIndices().getArray());
  const outward = OUTWARD_Z[name];
  let locks = null;
  if (outward) {
    // Include the narrow bevel and lip. LockBorder alone only protects open edges.
    locks = new Uint8Array(positions.length / 3);
    const facingOut = i => normals[3 * i + 2] * outward >= 0;
    for (let i = 0; i < indices.length; i += 3) {
      const a = indices[i], b = indices[i + 1], c = indices[i + 2];
      if (facingOut(a) || facingOut(b) || facingOut(c)) {
        locks[a] = locks[b] = locks[c] = 1;
      }
    }
  } else if (name === 'Hinges?_9') {
    // L/R decals sit only 0.0002 units above the two inward-facing pads.
    // Preserve the original surface underneath both in hinge-local coordinates.
    locks = new Uint8Array(positions.length / 3);
    for (let i = 0; i < locks.length; i++) {
      if (Math.abs(positions[3 * i + 1]) < 1.10 && positions[3 * i + 2] < 1.31) locks[i] = 1;
    }
  }

  const flags = ['LockBorder'];
  // Allow merging across split normals on this flat grille with continuous UVs.
  if (name === 'Mesh 2_23') flags.push('Permissive');

  // One pass from the source. Including normals protects rounded edges and highlights.
  const error = /cup|Slider|Hinges|Headband/i.test(name) ? 0.0006 : 0.012;
  const [result] = MeshoptSimplifier.simplifyWithAttributes(
    indices, positions, 3, normals, 3, [0.5, 0.5, 0.5], locks, target * 3, error, flags,
  );
  prim.getIndices().setArray(result);
  compactPrimitive(prim);
}

for (const node of root.listNodes()) {
  const name = node.getName();
  // Back plates are limited by error and the locked region, with no fixed face count.
  let budget = TARGETS[name];
  if (OUTWARD_Z[name]) budget = 0;
  if (name.startsWith('Hole ')) budget = 400;
  if (budget === undefined) continue;
  const prims = node.listChildren().flatMap(c => c.getMesh()?.listPrimitives() ?? []);
  const before = count(prims);
  if (before <= budget) continue;
  for (const p of prims) simplify(p, name, Math.round(budget * tris(p) / before));
  console.log(name, before, '->', count(prims));
}

// Keep the original transparent decals and grille PNGs. The USB insert is tiny
// even in the battery view, and its pattern repeats 5.2 times across the part.
const materials = new Map(root.listMaterials().map(m => [m.getName(), m]));
const insert = materials.get('Material');
const smallMaps = new Set([
  insert.getBaseColorTexture(), insert.getMetallicRoughnessTexture(), insert.getNormalTexture(),
  insert.getExtension('KHR_materials_specular').getSpecularTexture(),
  materials.get('Gold_matte_plastic').getBaseColorTexture(),
  materials.get('pINK_MATTE_PLASTIC_3.0').getBaseColorTexture(),
]);

for (const texture of root.listTextures()) {
  if (texture === grainMap) continue;
  const image = sharp(texture.getImage());
  const { hasAlpha } = await image.metadata();
  if (smallMaps.has(texture)) {
    image.resize(128, 128);
  } else if (hasAlpha) {
    continue;
  } else if (texture.listParents().includes(materials.get('White_leather'))) {
    image.resize(512, 512);
  }

  // Normal maps encode directions in the colour channels. Keep full chroma resolution.
  if (hasAlpha) {
    texture.setImage(await image.png({ compressionLevel: 9 }).toBuffer());
  } else {
    const normal = listTextureSlots(texture).includes('normalTexture');
    const bytes = await image.jpeg({
      quality: 92,
      mozjpeg: true,
      chromaSubsampling: normal ? '4:4:4' : '4:2:0',
    }).toBuffer();
    texture.setImage(bytes).setMimeType('image/jpeg');
  }
}

await doc.transform(dedup(), prune({ keepSolidTextures: true }));
const asset = root.getAsset();
asset.extras = { ...asset.extras, optimizedBy: 'XM5 Connect design/tools/optimize_model.mjs' };
console.log('Output triangles:', total());
await io.write(output, doc);

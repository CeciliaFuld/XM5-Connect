// Generates design/assets/colorways.json: per-colorway baseColorFactor overrides for wh1000xm5.glb.
// Textures in the source model are near-uniform light colours, so multiplying the factor
// (linear space) by target/average yields the target colour while keeping texture detail.
// Usage: node gen_colorways.mjs ../assets/wh1000xm5.glb ../assets/colorways.json
import { NodeIO } from '@gltf-transform/core';
import { ALL_EXTENSIONS } from '@gltf-transform/extensions';
import sharp from 'sharp';
import { writeFileSync } from 'node:fs';

const [, , input, output] = process.argv;
const lin = c => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4);
const hexLin = h => [1, 3, 5].map(i => lin(parseInt(h.slice(i, i + 2), 16) / 255));

// Material roles in the source model.
const ROLES = {
  shell: ['White_matte_plastic_2.0', 'white_gloss_plastic', 'pINK_MATTE_PLASTIC_3.0'],
  soft: ['White_leather'],
  grille: ['White_mesh'],
  micMesh: ['Gold_matte_plastic'],
};

// Target sRGB colours per role. null = keep the original texture colour (factor 1).
const COLORWAYS = {
  BLACK:           { name: '黑色',   accent: '#E8E2D6', swatch: '#1D1D1F', shell: '#262628', soft: '#1E1E20', grille: '#161618', micMesh: '#3A3634' },
  PLATINUM_SILVER: { name: '铂金银', accent: '#D9BF94', swatch: '#D8D4CC', shell: null,      soft: null,      grille: null,      micMesh: null },
  MIDNIGHT_BLUE:   { name: '午夜蓝', accent: '#86A8E6', swatch: '#283247', shell: '#2C3549', soft: '#252D3E', grille: '#1C2230', micMesh: '#565C6C' },
  SMOKY_PINK:      { name: '烟粉',   accent: '#E7A69B', swatch: '#CFB2AB', shell: '#CFB3AB', soft: '#C6A8A0', grille: '#AB918A', micMesh: '#C49A82' },
};

const doc = await new NodeIO().registerExtensions(ALL_EXTENSIONS).read(input);
const avg = {};
for (const m of doc.getRoot().listMaterials()) {
  const t = m.getBaseColorTexture();
  if (!t) continue;
  const { data, info } = await sharp(Buffer.from(t.getImage())).raw().toBuffer({ resolveWithObject: true });
  const s = [0, 0, 0], n = info.width * info.height;
  for (let i = 0; i < n; i++) for (let k = 0; k < 3; k++) s[k] += lin(data[i * info.channels + k] / 255);
  avg[m.getName()] = s.map(v => v / n);
}
const shellRef = avg['White_matte_plastic_2.0'];
const round = v => Math.round(v * 10000) / 10000;

const out = { model: 'wh1000xm5.glb', roles: ROLES, colorways: {} };
for (const [id, cw] of Object.entries(COLORWAYS)) {
  const materials = {};
  for (const [role, mats] of Object.entries(ROLES)) {
    for (const mat of mats) {
      const a = avg[mat];
      if (!a) continue;
      // Buttons use a pink texture in the source; always match the shell colour instead.
      const target = cw[role] ? hexLin(cw[role]) : (mat === 'pINK_MATTE_PLASTIC_3.0' ? shellRef : null);
      materials[mat] = target ? target.map((t, k) => round(t / a[k])).concat(1) : [1, 1, 1, 1];
    }
  }
  out.colorways[id] = { name: cw.name, accent: cw.accent, swatch: cw.swatch, materials };
}
writeFileSync(output, JSON.stringify(out, null, 2));
console.log(JSON.stringify(out.colorways.BLACK.materials));

import { NodeIO } from '@gltf-transform/core';
import { ALL_EXTENSIONS } from '@gltf-transform/extensions';
import sharp from 'sharp';
const io = new NodeIO().registerExtensions(ALL_EXTENSIONS);
const doc = await io.read(process.argv[2]);
const lin = c => { c /= 255; return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4; };
for (const m of doc.getRoot().listMaterials()) {
  const t = m.getBaseColorTexture();
  let avg = '-';
  if (t) {
    const { data, info } = await sharp(Buffer.from(t.getImage())).raw().toBuffer({ resolveWithObject: true });
    const sum = [0, 0, 0]; const n = info.width * info.height;
    for (let i = 0; i < n; i++) for (let k = 0; k < 3; k++) sum[k] += lin(data[i * info.channels + k]);
    avg = sum.map(s => (s / n).toFixed(3)).join(',') + ` (${t.getMimeType()} ${info.width}x${info.height} ${(t.getImage().byteLength / 1024) | 0}KB)`;
  }
  console.log(m.getName().padEnd(26), 'factor', m.getBaseColorFactor().map(v => v.toFixed(2)).join(','), 'texAvgLinear', avg, 'rough', m.getRoughnessFactor(), 'metal', m.getMetallicFactor());
}
let geo = 0;
for (const a of doc.getRoot().listAccessors()) geo += a.getByteLength();
console.log('geometry bytes', (geo / 1048576).toFixed(2), 'MB');

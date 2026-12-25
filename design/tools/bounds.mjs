import { NodeIO } from '@gltf-transform/core';
import { ALL_EXTENSIONS } from '@gltf-transform/extensions';
import { getBounds } from '@gltf-transform/core';
const io = new NodeIO().registerExtensions(ALL_EXTENSIONS);
const doc = await io.read(process.argv[2]);
const scene = doc.getRoot().getDefaultScene() ?? doc.getRoot().listScenes()[0];
const all = getBounds(scene);
console.log('scene', all.min.map(v => v.toFixed(3)), all.max.map(v => v.toFixed(3)));
for (const n of doc.getRoot().listNodes()) {
  if (!n.listChildren().some(c => c.getMesh())) continue;
  const b = getBounds(n);
  const c = b.min.map((v, i) => ((v + b.max[i]) / 2).toFixed(3));
  const s = b.min.map((v, i) => (b.max[i] - v).toFixed(3));
  const mats = [...new Set(n.listChildren().flatMap(ch => ch.getMesh()?.listPrimitives().map(p => p.getMaterial()?.getName()) ?? []))];
  console.log(n.getName().padEnd(22), 'center', c.join(','), ' size', s.join(','), ' ', mats.join('|'));
}

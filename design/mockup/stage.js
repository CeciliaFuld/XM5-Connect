// Shared 3D stage for the mockup. Loads the optimized WH-1000XM5 model (design/assets/wh1000xm5.glb)
// and applies colorways from design/assets/colorways.json.
// Model credit: "Sony wh 1000xm5" by Angelica_Andreasson (Sketchfab), CC-BY 4.0.
import * as THREE from 'three';
import { GLTFLoader } from 'three/addons/loaders/GLTFLoader.js';
import { RoomEnvironment } from 'three/addons/environments/RoomEnvironment.js';

const ASSETS = '../assets/';
export const CONFIG = await (await fetch(ASSETS + 'colorways.json')).json();
export const COLORWAYS = CONFIG.colorways;
const DARK_FINISHES = new Set(['BLACK', 'MIDNIGHT_BLUE']);

// Normalised model frame: cups along X (left cup at -X carries buttons + jack, right cup at +X
// carries USB-C + charging lamp), Y up, model width 1.6 and centred at the origin.
export const PRESETS = {
  HERO:    { target: [0, 0.0, 0],       az: 0.60,  el: 0.15,  d: 4.0 },
  NC:      { target: [0.35, -0.12, 0],  az: 1.20,  el: 0.12,  d: 3.3 },
  BATTERY: { target: [0.22, -0.45, 0],  az: 0.35,  el: -0.95, d: 2.2 },
  EQ:      { target: [0.25, -0.38, 0],  az: -0.95, el: 0.12,  d: 2.4 },
};

// The desktop canvas is nearly square. Leave room for its 10% edge fades
// while keeping the phone's viewing angles and the EQ / USB-C close-ups.
export const DESKTOP_PRESETS = {
  HERO:    { ...PRESETS.HERO,    target: [0, 0.04, 0],      d: 4.1 },
  NC:      { ...PRESETS.NC,      target: [0.13, 0.03, 0],   d: 4.05 },
  BATTERY: { ...PRESETS.BATTERY, target: [0.02, -0.24, 0],  d: 2.9 },
  EQ:      { ...PRESETS.EQ,      target: [-0.10, -0.39, 0], d: 2.65 },
};

// Anchor points in the normalised frame (derived from design/tools/bounds.mjs output).
const ANCHORS = {
  micHoles: [[-0.69, -0.136, 0.114], [0.69, -0.136, 0.114]],
  cushionCenter: [[-0.10, -0.43, 0], [0.10, -0.43, 0]],
};
const MODEL_ROT_Y = Math.PI / 2;   // source model has cups along Z
const MODEL_SCALE = 1.6 / 2.828;   // source cup-to-cup span 2.828

const gltfPromise = new GLTFLoader().loadAsync(ASSETS + CONFIG.model);

function buildEffects(root) {
  const ncRings = [], ripples = [];
  for (const [i, s] of [[0, -1], [1, 1]]) {
    const ring = new THREE.Mesh(
      new THREE.TorusGeometry(0.19, 0.005, 12, 128),
      new THREE.MeshBasicMaterial({ transparent: true, opacity: 0, blending: THREE.AdditiveBlending, depthWrite: false })
    );
    ring.rotation.y = Math.PI / 2;
    ring.scale.set(1, 1.18, 1);
    ring.position.set(...ANCHORS.cushionCenter[i]);
    ring.position.x = s * 0.085;
    root.add(ring); ncRings.push(ring);
    for (let k = 0; k < 3; k++) {
      const r = new THREE.Mesh(
        new THREE.TorusGeometry(0.035, 0.004, 8, 64),
        new THREE.MeshBasicMaterial({ transparent: true, opacity: 0, blending: THREE.AdditiveBlending, depthWrite: false })
      );
      r.rotation.y = Math.PI / 2;
      r.position.set(...ANCHORS.micHoles[i]);
      r.userData.phase = k / 3;
      root.add(r); ripples.push(r);
    }
  }
  return { ncRings, ripples };
}

export function createStage(canvas, presets = PRESETS) {
  const initial = presets.HERO;
  const renderer = new THREE.WebGLRenderer({ canvas, antialias: true, alpha: true, preserveDrawingBuffer: true });
  renderer.setPixelRatio(Math.min(window.devicePixelRatio, 2));
  renderer.toneMapping = THREE.ACESFilmicToneMapping;
  renderer.toneMappingExposure = 1.0;
  renderer.outputColorSpace = THREE.SRGBColorSpace;

  const scene = new THREE.Scene();
  const pmrem = new THREE.PMREMGenerator(renderer);
  scene.environment = pmrem.fromScene(new RoomEnvironment(), 0.04).texture;
  const key = new THREE.DirectionalLight(0xffffff, 1.4);
  key.position.set(2, 3, 2.5);
  scene.add(key);
  const rim = new THREE.DirectionalLight(0xffffff, 1.0);
  rim.position.set(-2.5, 1.5, -2.5);
  scene.add(rim);

  // The USB-C view looks up into the unlit side of the studio environment.
  const bounce = new THREE.HemisphereLight(0x000000, 0xffffff, 0);
  const portLight = new THREE.DirectionalLight(0xfff9f2, 0);
  portLight.position.set(0.55, -3, 1.9);
  scene.add(bounce, portLight);

  const root = new THREE.Group();
  scene.add(root);
  const fx = buildEffects(root);
  const materials = new Map();
  const decalAnisotropy = Math.min(8, renderer.capabilities.getMaxAnisotropy());

  const camera = new THREE.PerspectiveCamera(32, 1, 0.05, 50);
  const state = {
    colorway: 'BLACK', mode: 'NC', connected: true, enabled: true,
    preset: 'HERO',
    cam: { ...initial, target: new THREE.Vector3(...initial.target) },
    yaw: 0, dragYaw: 0, dragPitch: 0, dragging: false,
    lastInput: performance.now(), visible: true, loaded: false,
  };

  gltfPromise.then(gltf => {
    const model = gltf.scene.clone(true);
    model.traverse(o => {
      if (!o.isMesh) return;
      // Clone materials per stage so colorway changes are independent.
      const mats = Array.isArray(o.material) ? o.material : [o.material];
      const cloned = mats.map(m => {
        if (!materials.has(m.name)) {
          const c = m.clone();
          // In this GLB, Material.002–007 are L/R, power, Bluetooth, NC/AMB and SONY.
          const decal = /^Material\.00[2-7]$/.test(m.name);
          if (decal) {
            c.map.anisotropy = decalAnisotropy;
            // Keep the ink legible in shadow. The original alpha still defines each stroke.
            c.emissive.setHex(m.name === 'Material.003' ? 0xe55421 : 0xaaaaaa);
            if (m.name === 'Material.002' || m.name === 'Material.003') {
              // Crop padding around the printed disc, centred at UV (0.57, 0.50).
              c.map.center.set(0.57, 0.50);
              c.map.repeat.setScalar(0.76);
              c.alphaTest = 0.20;
            }
          }
          materials.set(m.name, { mat: c, base: c.color.clone(), opacity: c.opacity, transparent: c.transparent, decal });
        }
        return materials.get(m.name).mat;
      });
      o.material = Array.isArray(o.material) ? cloned : cloned[0];
    });
    const holder = new THREE.Group();
    holder.rotation.y = MODEL_ROT_Y;
    holder.scale.setScalar(MODEL_SCALE);
    const box = new THREE.Box3().setFromObject(model);
    model.position.sub(box.getCenter(new THREE.Vector3()));
    holder.add(model);
    root.add(holder);
    state.loaded = true;
    applyMaterials();
    wake();
  });

  const tmp = new THREE.Color();
  function applyMaterials() {
    const cw = COLORWAYS[state.colorway];
    const boostInk = state.connected && DARK_FINISHES.has(state.colorway);
    const op = state.connected ? 1 : 0.45;
    for (const [name, rec] of materials) {
      const f = cw.materials[name];
      const c = f ? tmp.setRGB(f[0], f[1], f[2]) : tmp.copy(rec.base);
      rec.mat.color.copy(c);
      if (rec.decal) {
        const strength = name === 'Material.007' ? 0.16 : 0.72;
        rec.mat.emissiveIntensity = boostInk ? strength : 0;
      }
      if (!state.connected) {
        const l = 0.2126 * c.r + 0.7152 * c.g + 0.0722 * c.b;
        rec.mat.color.lerp(new THREE.Color(l, l, l), 0.85);
      }
      rec.mat.transparent = rec.transparent || op < 1;
      rec.mat.opacity = rec.opacity * op;
      rec.mat.depthWrite = op === 1 && !rec.transparent;
      rec.mat.needsUpdate = true;
    }
    const accent = new THREE.Color(cw.accent);
    for (const r of fx.ncRings) {
      r.material.color.copy(accent);
      r.material.opacity = state.connected && state.mode === 'NC' ? 0.6 : 0;
    }
    for (const r of fx.ripples) r.material.color.copy(accent);
  }

  function resize() {
    const w = canvas.clientWidth, h = canvas.clientHeight;
    if (!w || !h) return;
    renderer.setSize(w, h, false);
    camera.aspect = w / h;
    camera.updateProjectionMatrix();
    wake();
  }
  new ResizeObserver(resize).observe(canvas);

  // Drag interaction
  let px = 0, py = 0;
  canvas.addEventListener('pointerdown', e => {
    if (!state.enabled) return;
    state.dragging = true; px = e.clientX; py = e.clientY;
    canvas.setPointerCapture(e.pointerId); state.lastInput = performance.now(); wake();
  });
  canvas.addEventListener('pointermove', e => {
    if (!state.dragging) return;
    state.dragYaw += (e.clientX - px) * 0.01;
    state.dragPitch = THREE.MathUtils.clamp(state.dragPitch + (e.clientY - py) * 0.006, -0.5, 0.5);
    px = e.clientX; py = e.clientY; state.lastInput = performance.now();
  });
  const end = () => { state.dragging = false; state.lastInput = performance.now(); wake(); };
  canvas.addEventListener('pointerup', end);
  canvas.addEventListener('pointercancel', end);

  document.addEventListener('visibilitychange', () => { state.visible = !document.hidden; if (state.visible) wake(); });

  let running = false, last = 0, lastFrame = 0;
  function wake() { if (!running && state.visible) { running = true; last = performance.now(); requestAnimationFrame(tick); } }

  function tick(now) {
    const dt = Math.min((now - last) / 1000, 0.1);
    last = now;
    const p = presets[state.preset];
    const k = 1 - Math.exp(-dt * 5);
    const kSpring = 1 - Math.exp(-dt * 7);
    const cam = state.cam;
    const tgt = new THREE.Vector3(...p.target);
    let busy = false, smooth = false;

    if (state.enabled) {
      cam.target.lerp(tgt, k); cam.az += (p.az - cam.az) * k; cam.el += (p.el - cam.el) * k; cam.d += (p.d - cam.d) * k;
      busy ||= cam.target.distanceTo(tgt) > 1e-3 || Math.abs(p.az - cam.az) > 1e-3 || Math.abs(p.d - cam.d) > 1e-3 || Math.abs(p.el - cam.el) > 1e-3;
      if (!state.dragging) {
        state.dragYaw *= 1 - kSpring; state.dragPitch *= 1 - kSpring;
        busy ||= Math.abs(state.dragYaw) > 1e-3 || Math.abs(state.dragPitch) > 1e-3;
      } else busy = true;
      smooth = busy;
      const idle = now - state.lastInput;
      const autoSpin = state.preset === 'HERO' && state.connected && !state.dragging && idle < 10000;
      if (autoSpin) { state.yaw += dt * 0.15; busy = true; }
      else if (state.preset !== 'HERO') {
        const wrapped = Math.atan2(Math.sin(state.yaw), Math.cos(state.yaw));
        state.yaw = wrapped * (1 - k);
        busy ||= Math.abs(state.yaw) > 1e-3;
      }
      const ambient = state.connected && state.mode === 'AMB';
      for (const r of fx.ripples) {
        if (ambient) {
          const t = ((now / 1000) * 0.45 + r.userData.phase) % 1;
          r.scale.setScalar(1 + t * 4.5);
          r.material.opacity = (1 - t) * 0.9;
        } else r.material.opacity = 0;
      }
      busy ||= ambient;
    } else {
      cam.target.copy(tgt); cam.az = p.az; cam.el = p.el; cam.d = p.d; state.yaw = 0; state.dragYaw = 0; state.dragPitch = 0;
      for (const r of fx.ripples) r.material.opacity = 0;
    }

    root.rotation.y = state.yaw + state.dragYaw;
    root.rotation.x = state.dragPitch;
    camera.position.set(
      cam.target.x + cam.d * Math.sin(cam.az) * Math.cos(cam.el),
      cam.target.y + cam.d * Math.sin(cam.el),
      cam.target.z + cam.d * Math.cos(cam.az) * Math.cos(cam.el)
    );
    camera.lookAt(cam.target);

    // Fade the underside lights with the actual camera motion, including static snapshots.
    const tilt = THREE.MathUtils.smoothstep(-cam.el, 0, -presets.BATTERY.el);
    const dark = DARK_FINISHES.has(state.colorway);
    key.intensity = 1.4 - tilt * 0.5;
    rim.intensity = 1 - tilt * 0.3;
    bounce.intensity = tilt * (dark ? 3.1 : 0.33);
    portLight.intensity = tilt * (dark ? 0.65 : 0.37);

    // Idle-only animation (auto-spin / ripples) throttled to 30fps.
    if (smooth || now - lastFrame >= 33 || !busy) { renderer.render(scene, camera); lastFrame = now; }

    if (busy && state.enabled && state.visible) requestAnimationFrame(tick);
    else running = false;
  }

  applyMaterials();
  resize();

  return {
    set(patch) {
      Object.assign(state, patch);
      if ('preset' in patch || 'connected' in patch) state.lastInput = performance.now();
      applyMaterials();
      wake();
      if (!state.enabled) { running = false; requestAnimationFrame(tick); }
    },
    get state() { return state; },
  };
}

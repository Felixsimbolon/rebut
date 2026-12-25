import * as THREE from "three";
import { OrbitControls } from "three/addons/OrbitControls.js";

const $ = (id) => document.getElementById(id);

// Stands fill the whole circle except the side the stage is on.
const SPAN = 2 * (Math.PI - 0.55);
const GAP = 0.1;
const FLOOR_R = 14;
const SEAT_PITCH = 0.85;
const ROW_DEPTH = 1;
const RISER = 0.42;
const EYE = 1.7;
const STAGE_W = 10;
const STAGE_D = 4.2;
const STAGE_H = 1.2;
const STAGE_Z = -(FLOOR_R - STAGE_D / 2 - 1);
const MOVE_MS = 900;

const clamp = (x, lo, hi) => Math.min(hi, Math.max(lo, x));
const sum = (list) => list.reduce((a, b) => a + b, 0);

function el(tag, className, value) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (value !== undefined) node.textContent = value;
  return node;
}

function countsText(stand, yours) {
  const text = stand.sold + " sold, " + stand.held + " held, " + stand.available + " available of " + stand.total;
  const own = [];
  if (yours.sold > 0) own.push(yours.sold + " sold");
  if (yours.held > 0) own.push(yours.held + " held");
  return own.length ? text + ". Yours: " + own.join(", ") + "." : text;
}

/** The visitor's tickets in one stand, never more than the stand shows as sold or held. */
function yoursIn(stand, mine) {
  let sold = 0;
  let held = 0;
  const seats = new Set();
  for (const m of mine) {
    if (m.categoryId === stand.id) {
      sold += m.sold;
      held += m.held;
      for (const index of m.seats) seats.add(index);
    }
  }
  return { sold: Math.min(sold, stand.sold), held: Math.min(held, stand.held), seats };
}

function mergeGeometries(parts) {
  const merged = new THREE.BufferGeometry();
  const position = [];
  const normal = [];
  const index = [];
  for (const part of parts) {
    const offset = position.length / 3;
    position.push(...part.attributes.position.array);
    normal.push(...part.attributes.normal.array);
    for (const i of part.index.array) index.push(i + offset);
    part.dispose();
  }
  merged.setAttribute("position", new THREE.Float32BufferAttribute(position, 3));
  merged.setAttribute("normal", new THREE.Float32BufferAttribute(normal, 3));
  merged.setIndex(index);
  return merged;
}

// Back of the seat is local +Z, so a rotation about Y by the stand angle turns it away from the floor.
function seatGeometry() {
  const base = new THREE.BoxGeometry(0.4, 0.3, 0.4);
  base.translate(0, 0.15, 0);
  const cushion = new THREE.BoxGeometry(0.62, 0.16, 0.56);
  cushion.translate(0, 0.38, -0.04);
  const back = new THREE.BoxGeometry(0.62, 0.5, 0.1);
  back.translate(0, 0.62, 0.3);
  return mergeGeometries([base, cushion, back]);
}

function webglWorks() {
  try {
    const probe = document.createElement("canvas");
    return Boolean(probe.getContext("webgl2") || probe.getContext("webgl"));
  } catch (e) {
    return false;
  }
}

/** Lays the stands round the floor: seats per row, rows, the angle each stand covers and one scale for all seats. */
function layout(stands) {
  const n = stands.length;
  const info = stands.map((stand) => {
    const perRow = Math.min(Math.max(1, stand.total), Math.max(3, Math.ceil(Math.sqrt(stand.total * 2.2))));
    return { stand, perRow, rows: Math.max(1, Math.ceil(stand.total / perRow)) };
  });
  const free = SPAN - GAP * (n - 1);
  const angles = (k) => info.map((i) => (i.perRow * SEAT_PITCH * k) / (FLOOR_R + (i.rows * ROW_DEPTH * k) / 2));
  let scale = 1;
  for (let i = 0; i < 8; i++) scale *= Math.pow(free / sum(angles(scale)), 0.8);
  scale = clamp(scale, 0.35, 2);
  let widths = angles(scale);
  const used = sum(widths);
  if (used > free) widths = widths.map((w) => (w * free) / used);
  // The first stand sits in the middle of the far side, the next ones alternate outwards from it.
  const order = [];
  info.forEach((_, i) => (i % 2 ? order.unshift(i) : order.push(i)));
  let at = -(sum(widths) + GAP * (n - 1)) / 2;
  const placed = [];
  for (const k of order) {
    placed[k] = { ...info[k], scale, angle: widths[k], start: at, dr: ROW_DEPTH * scale, riser: RISER * scale };
    at += widths[k] + GAP;
  }
  return placed;
}

export function mount() {
  const box = $("stadium-box");
  const note = $("stadium-state");
  const fallback = $("stadium-fallback");
  const viewport = $("stadium-viewport");
  const tagsHost = $("stadium-tags");
  const back = $("stadium-back");
  const status = $("stadium-view");
  const list = $("stadium-list");
  const panel = $("view-stadium");

  $("stadium-to-stands").addEventListener("click", () => $("tab-tiles").click());

  const unsupported = () => {
    fallback.hidden = false;
    note.hidden = true;
    $("stadium-key").hidden = true;
    return { update() {}, setActive() {} };
  };

  if (!webglWorks()) return unsupported();

  let renderer;
  try {
    renderer = new THREE.WebGLRenderer({ antialias: true });
  } catch (e) {
    return unsupported();
  }
  renderer.domElement.setAttribute("role", "img");
  renderer.domElement.setAttribute("aria-label", "3D view of the stadium. The list under it has the same stands and counts.");
  viewport.appendChild(renderer.domElement);

  const scene = new THREE.Scene();
  const camera = new THREE.PerspectiveCamera(45, 1, 0.1, 600);
  const controls = new OrbitControls(camera, renderer.domElement);
  controls.enablePan = false;
  controls.minPolarAngle = 0.15;
  controls.maxPolarAngle = 1.45;

  scene.add(new THREE.HemisphereLight(0xffffff, 0x8a8a8a, 1.6));
  const sun = new THREE.DirectionalLight(0xffffff, 1.4);
  sun.position.set(-20, 40, 25);
  scene.add(sun);

  const seatShape = seatGeometry();
  const seatMaterial = new THREE.MeshLambertMaterial({ color: 0xffffff });
  const tierMaterial = new THREE.MeshLambertMaterial({ side: THREE.DoubleSide, flatShading: true });
  const floorMaterial = new THREE.MeshLambertMaterial();
  const stageMaterial = new THREE.MeshLambertMaterial();
  const stageTopMaterial = new THREE.MeshLambertMaterial();
  const palette = [new THREE.Color(), new THREE.Color(), new THREE.Color(), new THREE.Color()];

  const floor = new THREE.Mesh(new THREE.CircleGeometry(FLOOR_R + 0.5, 64), floorMaterial);
  floor.rotation.x = -Math.PI / 2;
  scene.add(floor);
  const platform = new THREE.Mesh(new THREE.BoxGeometry(STAGE_W, STAGE_H, STAGE_D), stageTopMaterial);
  platform.position.set(0, STAGE_H / 2, STAGE_Z);
  const screen = new THREE.Mesh(new THREE.BoxGeometry(STAGE_W, 4.5, 0.3), stageMaterial);
  screen.position.set(0, STAGE_H + 2.25, STAGE_Z - STAGE_D / 2 + 0.3);
  scene.add(platform, screen);
  for (const side of [-1, 1]) {
    const speaker = new THREE.Mesh(new THREE.BoxGeometry(1.2, 3, 1.2), stageMaterial);
    speaker.position.set(side * (STAGE_W / 2 + 1), 1.5, STAGE_Z);
    scene.add(speaker);
  }

  const stageTag = el("span", "stadium-tag", "Stage");
  tagsHost.appendChild(stageTag);
  const stageAnchor = new THREE.Vector3(0, STAGE_H + 5.2, STAGE_Z);

  const lookAtStage = new THREE.Vector3(0, STAGE_H + 1.6, STAGE_Z);
  const raycaster = new THREE.Raycaster();
  const pointer = new THREE.Vector2();
  const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
  const darkScheme = window.matchMedia("(prefers-color-scheme: dark)");

  let shown = false;
  let raf = 0;
  let dirty = true;
  let size = { w: 0, h: 0 };
  let built = null;
  let current = null;
  let overview = { pos: new THREE.Vector3(0, 30, 40), look: new THREE.Vector3(0, 1, 0) };
  let move = null;
  let inStand = -1;
  let outerRadius = 0;
  // True until the viewer orbits, so a resize can still refit the overview.
  let pristine = true;

  function active() {
    return shown && !document.hidden;
  }

  function request() {
    dirty = true;
    if (!raf && active()) raf = requestAnimationFrame(frame);
  }

  function readTheme() {
    const css = getComputedStyle(document.documentElement);
    const get = (name) => css.getPropertyValue(name).trim();
    palette[0].set(get("--seat-available"));
    palette[1].set(get("--seat-held"));
    palette[2].set(get("--seat-sold"));
    palette[3].set(get("--seat-yours"));
    tierMaterial.color.set(get("--venue-tier"));
    floorMaterial.color.set(get("--venue-floor"));
    stageMaterial.color.set(get("--venue-stage"));
    stageTopMaterial.color.set(get("--venue-stage-top"));
    scene.background = new THREE.Color(get("--bg"));
    if (built) for (const stand of built.stands) paint(stand, true);
    request();
  }

  // states is the seat by seat picture of a numbered stand, or undefined when Inventory only counts it.
  function paint(stand, force) {
    const states = stand.seats;
    const total = stand.layout.stand.total;
    const sold = clamp(stand.data.sold, 0, total);
    const held = clamp(stand.data.held, 0, total - sold);
    let changed = false;
    // Seats are counts, so the visitor's are the last of the sold seats and the last of the held seats.
    const yours = stand.yours;
    for (let i = 0; i < total; i++) {
      let want;
      if (states) {
        const taken = states[i] === "S" ? 2 : states[i] === "H" ? 1 : 0;
        want = taken && yours.seats.has(i) ? 3 : taken;
      } else {
        want = i < sold ? (i >= sold - yours.sold ? 3 : 2) : i < sold + held ? (i >= sold + held - yours.held ? 3 : 1) : 0;
      }
      if (force || stand.states[i] !== want) {
        stand.mesh.setColorAt(i, palette[want]);
        stand.states[i] = want;
        changed = true;
      }
    }
    if (changed) {
      stand.mesh.instanceColor.needsUpdate = true;
      request();
    }
  }

  function clearStands() {
    if (!built) return;
    for (const stand of built.stands) {
      scene.remove(stand.group);
      stand.terrace.geometry.dispose();
      stand.mesh.dispose();
      stand.tag.remove();
    }
    list.replaceChildren();
    built = null;
  }

  // Far enough that the whole bowl fits the width of the canvas, which matters on a narrow phone.
  function overviewPose(outer) {
    const aspect = size.w && size.h ? size.w / size.h : 1.6;
    const distance = outer * Math.max(2.2, 3 / (2 * Math.tan(Math.PI / 8) * aspect));
    const dir = new THREE.Vector3(0.18, 0.66, 0.73).normalize();
    return { pos: dir.multiplyScalar(distance), look: new THREE.Vector3(0, 1, 0) };
  }

  function build(stands) {
    clearStands();
    const placed = layout(stands);
    const placedStands = [];
    const matrix = new THREE.Matrix4();
    const quaternion = new THREE.Quaternion();
    const up = new THREE.Vector3(0, 1, 0);
    let outer = FLOOR_R + 4;
    placed.forEach((l, index) => {
      const group = new THREE.Group();
      const profile = [new THREE.Vector2(FLOOR_R, 0)];
      for (let row = 0; row < l.rows; row++) {
        const height = (row + 1) * l.riser;
        profile.push(new THREE.Vector2(FLOOR_R + row * l.dr, height), new THREE.Vector2(FLOOR_R + (row + 1) * l.dr, height));
      }
      profile.push(new THREE.Vector2(FLOOR_R + l.rows * l.dr, 0));
      const terrace = new THREE.Mesh(
        new THREE.LatheGeometry(profile, Math.max(2, Math.ceil(l.angle * 12)), l.start, l.angle), tierMaterial);
      terrace.userData.index = index;
      group.add(terrace);

      const mesh = new THREE.InstancedMesh(seatShape, seatMaterial, l.stand.total);
      for (let i = 0; i < l.stand.total; i++) {
        const row = Math.floor(i / l.perRow);
        const inRow = row === l.rows - 1 ? l.stand.total - row * l.perRow : l.perRow;
        const col = (i % l.perRow) + (l.perRow - inRow) / 2;
        const phi = l.start + ((col + 0.5) * l.angle) / l.perRow;
        const radius = FLOOR_R + (row + 0.5) * l.dr;
        quaternion.setFromAxisAngle(up, phi);
        matrix.compose(new THREE.Vector3(radius * Math.sin(phi), (row + 1) * l.riser, radius * Math.cos(phi)), quaternion,
          new THREE.Vector3(l.scale, l.scale, l.scale));
        mesh.setMatrixAt(i, matrix);
      }
      group.add(mesh);
      scene.add(group);
      outer = Math.max(outer, FLOOR_R + l.rows * l.dr + 2);

      const tag = el("span", "stadium-tag");
      const tagName = el("strong", "", l.stand.name);
      const tagCounts = el("span", "stadium-tag-counts");
      tag.append(tagName, tagCounts);
      tagsHost.appendChild(tag);
      const mid = l.start + l.angle / 2;
      const rim = FLOOR_R + l.rows * l.dr + 1;
      const anchor = new THREE.Vector3(rim * Math.sin(mid), l.rows * l.riser + 1.5, rim * Math.cos(mid));

      const item = el("li", "stand-row");
      const name = el("strong", "", l.stand.name);
      const counts = el("span", "stand-row-counts");
      const go = el("button", "", "View from " + l.stand.name);
      go.type = "button";
      go.addEventListener("click", () => enterStand(index));
      item.append(name, counts, go);
      list.appendChild(item);

      placedStands.push({ layout: l, group, terrace, mesh, tag, tagCounts, anchor, counts, go, data: l.stand,
        yours: { sold: 0, held: 0 }, states: new Int8Array(l.stand.total).fill(-1) });
    });
    built = { stands: placedStands, key: layoutKey(stands) };
    outerRadius = outer;
    overview = overviewPose(outer);
    pristine = true;
    controls.minDistance = outer * 1.2;
    controls.maxDistance = outer * 4.5;
    inStand = -1;
    move = null;
    showMode();
    camera.position.copy(overview.pos);
    controls.target.copy(overview.look);
    controls.enabled = true;
    controls.update();
    readTheme();
  }

  function layoutKey(stands) {
    return stands.map((x) => x.id + ":" + x.total).join(",");
  }

  function standPose(stand) {
    const l = stand.layout;
    const row = Math.min(l.rows - 1, Math.floor(l.rows * 0.55));
    const phi = l.start + l.angle / 2;
    const radius = FLOOR_R + (row + 0.5) * l.dr;
    const pos = new THREE.Vector3(radius * Math.sin(phi), (row + 1) * l.riser + EYE * Math.max(l.scale, 0.8),
      radius * Math.cos(phi));
    return { pos, look: lookAtStage.clone() };
  }

  function showMode() {
    back.hidden = inStand < 0;
    tagsHost.classList.toggle("in-stand", inStand >= 0);
    status.textContent = inStand < 0 ? "Overview. Drag to turn, scroll to zoom, or choose a stand."
      : "Looking at the stage from " + built.stands[inStand].layout.stand.name + ". Back to overview to return.";
  }

  function travel(target, done) {
    controls.enabled = false;
    const from = { pos: camera.position.clone(), look: controls.target.clone() };
    if (reducedMotion.matches || !active()) {
      pose(target);
      done();
      return;
    }
    move = { from, target, start: performance.now(), done };
    request();
  }

  function pose(target) {
    camera.position.copy(target.pos);
    controls.target.copy(target.look);
    camera.lookAt(target.look);
    request();
  }

  function enterStand(index) {
    if (!built || index === inStand) return;
    inStand = index;
    showMode();
    travel(standPose(built.stands[index]), () => {});
    back.focus();
  }

  function leaveStand() {
    if (inStand < 0) return;
    const index = inStand;
    inStand = -1;
    showMode();
    travel(overview, () => {
      controls.enabled = true;
      controls.update();
    });
    if (built && built.stands[index]) built.stands[index].go.focus();
  }

  back.addEventListener("click", leaveStand);
  panel.addEventListener("keydown", (event) => {
    if (event.key === "Escape") leaveStand();
  });

  function pick(event) {
    const rect = renderer.domElement.getBoundingClientRect();
    pointer.set(((event.clientX - rect.left) / rect.width) * 2 - 1, -((event.clientY - rect.top) / rect.height) * 2 + 1);
    raycaster.setFromCamera(pointer, camera);
    const hits = raycaster.intersectObjects(built.stands.map((s) => s.terrace), false);
    return hits.length ? hits[0].object.userData.index : -1;
  }

  let down = null;
  renderer.domElement.addEventListener("pointerdown", (event) => {
    down = { x: event.clientX, y: event.clientY };
  });
  renderer.domElement.addEventListener("pointerup", (event) => {
    if (!down || !built || inStand >= 0 || move) return;
    const moved = Math.hypot(event.clientX - down.x, event.clientY - down.y);
    down = null;
    if (moved < 5) {
      const index = pick(event);
      if (index >= 0) enterStand(index);
    }
  });
  let hoverWait = false;
  renderer.domElement.addEventListener("pointermove", (event) => {
    if (hoverWait || !built || inStand >= 0 || move || event.buttons) return;
    hoverWait = true;
    requestAnimationFrame(() => {
      hoverWait = false;
      if (built && inStand < 0) renderer.domElement.style.cursor = pick(event) >= 0 ? "pointer" : "";
    });
  });

  controls.addEventListener("change", request);
  controls.addEventListener("start", () => { pristine = false; });

  function place(tag, anchor, w, h) {
    const v = anchor.clone().project(camera);
    tag.hidden = v.z > 1;
    const half = tag.offsetWidth / 2 + 2;
    const x = clamp((v.x * 0.5 + 0.5) * w, half, w - half);
    tag.style.transform = "translate(" + (x | 0) + "px," + (((-v.y * 0.5 + 0.5) * h) | 0) + "px)";
  }

  function frame(now) {
    raf = 0;
    if (!active()) return;
    resize();
    if (move) {
      const t = clamp((now - move.start) / MOVE_MS, 0, 1);
      const e = t < 0.5 ? 2 * t * t : 1 - Math.pow(-2 * t + 2, 2) / 2;
      camera.position.lerpVectors(move.from.pos, move.target.pos, e);
      controls.target.lerpVectors(move.from.look, move.target.look, e);
      camera.lookAt(controls.target);
      dirty = true;
      if (t >= 1) {
        const done = move.done;
        move = null;
        done();
      }
    }
    if (dirty && size.w) {
      dirty = false;
      renderer.render(scene, camera);
      if (built && inStand < 0) for (const stand of built.stands) place(stand.tag, stand.anchor, size.w, size.h);
      place(stageTag, stageAnchor, size.w, size.h);
    }
    if (move) request();
  }

  function resize() {
    const w = viewport.clientWidth;
    const h = viewport.clientHeight;
    if (!w || !h || (w === size.w && h === size.h)) return;
    size = { w, h };
    if (built && pristine && inStand < 0 && !move) {
      overview = overviewPose(outerRadius);
      camera.position.copy(overview.pos);
      controls.update();
    }
    renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 1.5));
    renderer.setSize(w, h, false);
    camera.aspect = w / h;
    camera.updateProjectionMatrix();
    dirty = true;
  }

  new ResizeObserver(() => request()).observe(viewport);
  document.addEventListener("visibilitychange", request);
  darkScheme.addEventListener("change", () => requestAnimationFrame(readTheme));

  function showBox(on) {
    box.hidden = !on;
    list.hidden = !on;
  }

  return {
    setActive(on) {
      shown = on;
      if (on) request();
    },
    update(view) {
      if (view.status === "none") {
        clearStands();
        showBox(false);
        note.hidden = false;
        note.textContent = view.idle ? "No rush yet. Start one to see its stands." : "Reading the tickets from Inventory.";
        return;
      }
      if (view.status === "unavailable") {
        note.hidden = false;
        note.textContent = "Inventory is not answering (" + view.reason + "). The seats show the last counts until it does.";
        return;
      }
      note.hidden = true;
      showBox(true);
      const stands = view.stands;
      if (!built || built.key !== layoutKey(stands)) {
        build(stands);
        resize();
      }
      built.stands.forEach((stand, i) => {
        stand.data = stands[i];
        stand.seats = view.seats.get(stands[i].id);
        stand.yours = yoursIn(stands[i], view.mine || []);
        stand.counts.textContent = countsText(stands[i], stand.yours);
        stand.tagCounts.textContent = stands[i].sold + " sold, " + stands[i].held + " held, " + stands[i].available + " available";
        paint(stand, false);
      });
    },
  };
}

// Artwork made from an event's name, so every event has a poster without any image file or photo. The same name always
// gives the same picture: the name seeds a small random generator that picks a palette, a composition and its shapes.
const NS = "http://www.w3.org/2000/svg";
const W = 400;
const H = 250;
// Two posters of one name must not share a gradient id: a reference to a gradient inside a hidden copy draws nothing.
let made = 0;

// Each palette: background from, background to, three shape colours. Chosen to sit with the page's green and saffron.
const PALETTES = [
  ["#0e4d5c", "#1a8a8a", "#f5b236", "#fdf0d0", "#0e4d5c"],
  ["#7a2e1b", "#c2562f", "#f5c76a", "#fbe7cf", "#3d1a10"],
  ["#2f4a1f", "#6b8f3a", "#f2d479", "#f7f0d8", "#1f3014"],
  ["#162447", "#2f5d9b", "#ffd166", "#e7eefc", "#0d1730"],
  ["#5c1a33", "#a8325c", "#ffc857", "#ffe8ec", "#33101d"],
  ["#2b2b2b", "#5a5a52", "#f5b236", "#efe7d2", "#cfc6ad"],
  ["#0d5c63", "#44a1a0", "#ef6f6c", "#fde8d7", "#07373b"],
  ["#54411a", "#a98a2e", "#fff1bf", "#f6e5a4", "#2e2308"],
];

function hash(text) {
  let h = 2166136261;
  for (let i = 0; i < text.length; i++) {
    h ^= text.charCodeAt(i);
    h = Math.imul(h, 16777619);
  }
  return h >>> 0;
}

function generator(seed) {
  let a = seed;
  return () => {
    a = (a + 0x6d2b79f5) | 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

function node(tag, attrs, parent) {
  const n = document.createElementNS(NS, tag);
  for (const [k, v] of Object.entries(attrs)) n.setAttribute(k, String(v));
  if (parent) parent.append(n);
  return n;
}

const between = (rand, lo, hi) => lo + rand() * (hi - lo);

const COMPOSITIONS = [
  // Sun over hills.
  (g, rand, p) => {
    node("circle", { cx: between(rand, 90, 310), cy: between(rand, 70, 110), r: between(rand, 38, 62), fill: p[2] }, g);
    for (let i = 0; i < 3; i++) {
      const y = 150 + i * 28;
      const lift = between(rand, 20, 50);
      node("path", { d: `M0 ${y} Q ${between(rand, 80, 160)} ${y - lift} 200 ${y} T ${W} ${y - 8} V ${H} H0 Z`, fill: p[3 + (i % 2)], opacity: 0.55 + i * 0.2 }, g);
    }
  },
  // Slanted bands.
  (g, rand, p) => {
    for (let i = 0; i < 4; i++) {
      const x = between(rand, -40, 340);
      const w = between(rand, 30, 110);
      node("path", { d: `M${x} ${H} L${x + 90} 0 L${x + 90 + w} 0 L${x + w} ${H} Z`, fill: p[2 + (i % 3)], opacity: between(rand, 0.55, 0.95) }, g);
    }
  },
  // Rings around an off-centre point.
  (g, rand, p) => {
    const cx = between(rand, 120, 280);
    const cy = between(rand, 80, 170);
    for (let i = 5; i >= 1; i--) {
      node("circle", { cx, cy, r: i * 34, fill: i % 2 ? p[2] : p[3], opacity: 0.35 + (5 - i) * 0.14 }, g);
    }
    node("circle", { cx, cy, r: 14, fill: p[4] }, g);
  },
  // Equaliser bars, the shape of a stage light rig.
  (g, rand, p) => {
    const bars = 14;
    const width = W / bars;
    for (let i = 0; i < bars; i++) {
      const h = between(rand, 50, 190);
      node("rect", { x: i * width + 3, y: H - h, width: width - 6, height: h, rx: 3, fill: p[2 + (i % 3)], opacity: between(rand, 0.6, 0.95) }, g);
    }
  },
  // Spotlight rays from the top.
  (g, rand, p) => {
    const ox = between(rand, 120, 280);
    for (let i = 0; i < 6; i++) {
      const a = between(rand, -1.0, 1.0);
      const spread = between(rand, 0.08, 0.2);
      const len = 380;
      const left = [ox + Math.sin(a - spread) * len, Math.cos(a - spread) * len];
      const right = [ox + Math.sin(a + spread) * len, Math.cos(a + spread) * len];
      node("path", { d: `M${ox} -10 L${left[0]} ${left[1]} L${right[0]} ${right[1]} Z`, fill: p[2 + (i % 2)], opacity: between(rand, 0.35, 0.7) }, g);
    }
    node("circle", { cx: ox, cy: -4, r: 26, fill: p[3] }, g);
  },
];

function initials(name) {
  const words = name.split(/\s+/).filter((w) => /^\p{L}/u.test(w));
  // Capitalised words first, so "of" and "the" do not become the monogram.
  const proper = words.filter((w) => /^\p{Lu}/u.test(w));
  const letters = (proper.length >= 2 ? proper : words).slice(0, 2).map((w) => Array.from(w)[0].toUpperCase());
  return letters.join("") || "R";
}

/** A decorative poster for an event name. It has no text of its own for assistive technology: the name sits beside it. */
export function poster(name) {
  const seed = hash(name || "event");
  const rand = generator(seed);
  const palette = PALETTES[seed % PALETTES.length];
  const compose = COMPOSITIONS[Math.floor(rand() * COMPOSITIONS.length)];
  const svg = node("svg", { viewBox: `0 0 ${W} ${H}`, width: W, height: H, preserveAspectRatio: "xMidYMax slice", "aria-hidden": "true", focusable: "false", class: "poster" });
  const id = "poster-" + ++made;
  const defs = node("defs", {}, svg);
  const gradient = node("linearGradient", { id, x1: 0, y1: 0, x2: 1, y2: 1 }, defs);
  node("stop", { offset: 0, "stop-color": palette[0] }, gradient);
  node("stop", { offset: 1, "stop-color": palette[1] }, gradient);
  node("rect", { width: W, height: H, fill: `url(#${id})` }, svg);
  const shapes = node("g", {}, svg);
  compose(shapes, rand, palette);
  // The monogram gives a poster without any shapes in its corner a reading anchor, and tells two events apart at a glance.
  const mono = node("text", { x: 20, y: H - 18, "font-size": 64, "font-weight": 800, fill: palette[3], opacity: 0.92, "font-family": "Bricolage Grotesque, system-ui, sans-serif", "letter-spacing": -2 }, svg);
  mono.textContent = initials(name || "");
  return svg;
}

/** A row of vertical bars from an order id: a stand-in for a ticket code. It encodes nothing and no scanner can read it. */
export function demoBars(seedText) {
  const rand = generator(hash(seedText || "order"));
  const svg = node("svg", { viewBox: "0 0 160 44", width: 160, height: 44, "aria-hidden": "true", focusable: "false", class: "bars" });
  let x = 0;
  while (x < 158) {
    const w = rand() < 0.5 ? 2 : rand() < 0.6 ? 4 : 6;
    if (rand() < 0.62) node("rect", { x, y: 0, width: w, height: 44 }, svg);
    x += w + 2;
  }
  return svg;
}

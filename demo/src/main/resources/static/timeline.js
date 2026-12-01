// The rush timeline: two small charts that share one time axis and one crosshair, drawn as inline SVG.
// Top: sold and held tickets stacked, against the total. Bottom: accepted orders per second. They are two
// panels, not one chart with two y-scales, so neither scale can be read against the other's axis by mistake.
const NS = "http://www.w3.org/2000/svg";

const PAD_L = 46;
const PAD_R = 12;
const A_TOP = 24;
// Labels and gaps outside the two plots: the top label, the bottom panel's label, the time axis and its title. A short
// chart (a laptop window) drops the time axis title, which the tooltip and the summary also say.
const CHROME = 120;
const SHORT = 240;

/** The two panels share whatever height the chart box has (app.css sets it), about two thirds to the tickets. */
function layout(height) {
  const short = height < SHORT;
  const plots = height - CHROME + (short ? 24 : 0);
  const bH = Math.round(plots * 0.32);
  const aH = plots - bH;
  return { HEIGHT: height, A_H: aH, B_TOP: A_TOP + aH + 48, B_H: bH, short };
}

function svg(tag, attrs, parent) {
  const node = document.createElementNS(NS, tag);
  for (const [name, value] of Object.entries(attrs || {})) node.setAttribute(name, String(value));
  if (parent) parent.appendChild(node);
  return node;
}

function html(tag, className, text) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
}

/** Whole-number axis ticks from 0 up to and including `max`, at most `count` of them or one more. */
function ticksFor(max, count) {
  const steps = [1, 2, 5, 10, 15, 20, 25, 30, 50, 60, 100, 120, 150, 200, 250, 300, 500, 600, 1000, 2000, 2500, 5000, 10000, 20000, 50000];
  const step = steps.find((x) => max / x <= count) || steps[steps.length - 1];
  const list = [];
  for (let v = 0; v <= max + 1e-9; v += step) list.push(v);
  return list;
}

function niceCeil(value) {
  if (value <= 1) return 1;
  const ticks = ticksFor(value, 3);
  const last = ticks[ticks.length - 1];
  const step = ticks.length > 1 ? ticks[1] : 1;
  return last >= value ? last : last + step;
}

function whole(n) {
  return Math.round(n).toLocaleString("en-US");
}

function rateText(n) {
  return n === null || n === undefined ? "no data" : (n >= 10 ? Math.round(n) : Math.round(n * 10) / 10).toString();
}

export function summary(model) {
  const { samples, total } = model;
  if (samples.length === 0) return "No rush yet.";
  const last = samples[samples.length - 1];
  const share = total > 0 ? Math.round((last.sold / total) * 100) : 0;
  let words = "After " + Math.round(last.t) + " s: " + whole(last.sold) + " of " + whole(total) + " tickets sold (" + share + " percent), "
    + whole(last.held) + " held.";
  if (model.soldOutAt !== null) words += " All tickets were sold at " + Math.round(model.soldOutAt) + " s.";
  let peak = null;
  for (const s of samples) if (s.rate !== null && (peak === null || s.rate > peak.rate)) peak = s;
  words += peak ? " Accepted orders per second peaked at " + rateText(peak.rate) + " at " + Math.round(peak.t) + " s."
    : " Accepted orders per second are not available in this data.";
  return words;
}

export function mount(host) {
  const wrap = html("div", "chart-wrap");
  wrap.tabIndex = 0;
  wrap.setAttribute("role", "img");
  const canvas = svg("svg", { class: "chart-svg", focusable: "false", "aria-hidden": "true" });
  const tip = html("div", "chart-tip");
  tip.hidden = true;
  tip.setAttribute("aria-hidden", "true");
  wrap.append(canvas, tip);
  const status = html("p", "sr-only");
  status.setAttribute("role", "status");
  const note = html("p", "chart-note muted");
  const details = document.createElement("details");
  details.className = "chart-table";
  details.appendChild(html("summary", "", "Show the numbers as a table"));
  const tableHost = html("div", "chart-table-scroll");
  details.appendChild(tableHost);
  host.append(wrap, status, note, details);

  let model = { samples: [], total: 0, soldOutAt: null };
  // The reader's position as a time in seconds; null when nobody points or focuses the chart.
  let cursor = null;
  let width = 0;
  let height = 0;
  let geometry = null;

  function nearest(t) {
    const list = model.samples;
    let best = 0;
    for (let i = 1; i < list.length; i++) if (Math.abs(list[i].t - t) < Math.abs(list[best].t - t)) best = i;
    return best;
  }

  function draw() {
    width = Math.max(280, wrap.clientWidth);
    height = Math.max(150, wrap.clientHeight);
    const { HEIGHT, A_H, B_TOP, B_H, short } = layout(height);
    canvas.setAttribute("width", width);
    canvas.setAttribute("height", HEIGHT);
    canvas.setAttribute("viewBox", "0 0 " + width + " " + HEIGHT);
    canvas.replaceChildren();
    const list = model.samples;
    if (list.length < 2) {
      tip.hidden = true;
      geometry = null;
      return;
    }
    const total = Math.max(1, model.total);
    // The axis starts where this page's first snapshot is, so a page opened mid-rush does not draw a blank stretch.
    const tMin = Math.floor(list[0].t);
    const tMax = Math.max(tMin + 10, list[list.length - 1].t);
    const plotW = width - PAD_L - PAD_R;
    const x = (t) => PAD_L + ((t - tMin) / (tMax - tMin)) * plotW;
    const yA = (v) => A_TOP + A_H - (Math.min(v, total) / total) * A_H;
    let rateMax = 1;
    for (const s of list) if (s.rate !== null && s.rate > rateMax) rateMax = s.rate;
    const topB = niceCeil(rateMax);
    const yB = (v) => B_TOP + B_H - (Math.min(v, topB) / topB) * B_H;
    geometry = { tMin, tMax, plotW };

    const grid = svg("g", { class: "chart-grid" }, canvas);
    const labels = svg("g", { class: "chart-axis" }, canvas);
    // Labels need about 16 px each, so a low plot gets only its bottom and top lines.
    for (const v of ticksFor(total, A_H < 90 ? 1 : 3)) {
      svg("line", { x1: PAD_L, x2: width - PAD_R, y1: yA(v), y2: yA(v) }, grid);
      svg("text", { x: PAD_L - 8, y: yA(v) + 4, "text-anchor": "end" }, labels).textContent = whole(v);
    }
    for (const v of ticksFor(topB, B_H < 48 ? 1 : 2)) {
      svg("line", { x1: PAD_L, x2: width - PAD_R, y1: yB(v), y2: yB(v) }, grid);
      svg("text", { x: PAD_L - 8, y: yB(v) + 4, "text-anchor": "end" }, labels).textContent = whole(v);
    }
    const stepTicks = ticksFor(tMax - tMin, width < 480 ? 5 : 9);
    const step = stepTicks.length > 1 ? stepTicks[1] : 1;
    for (let t = Math.ceil(tMin / step) * step; t <= tMax + 1e-9; t += step) {
      svg("text", { x: x(t), y: B_TOP + B_H + 18, "text-anchor": t === tMin ? "start" : "middle" }, labels).textContent = String(t);
    }
    svg("text", { x: PAD_L, y: 14, class: "chart-label" }, labels).textContent = "Tickets, out of " + whole(model.total);
    svg("text", { x: PAD_L, y: B_TOP - 10, class: "chart-label" }, labels).textContent = "Accepted orders per second";
    if (!short) svg("text", { x: PAD_L + plotW / 2, y: HEIGHT - 6, "text-anchor": "middle", class: "chart-label" }, labels).textContent = "Seconds into the rush";

    // Held sits on top of sold. The 2 px surface-coloured line between them is the gap that keeps the two fills apart.
    const first = list[0];
    const lastS = list[list.length - 1];
    const edge = (fn) => list.map((s) => x(s.t).toFixed(1) + "," + fn(s).toFixed(1));
    const base = yA(0).toFixed(1);
    svg("polygon", { class: "ar-held", points: edge((s) => yA(s.sold + s.held)).concat(edge((s) => yA(s.sold)).reverse()).join(" ") }, canvas);
    svg("polygon", { class: "ar-sold", points: [x(first.t).toFixed(1) + "," + base].concat(edge((s) => yA(s.sold)), [x(lastS.t).toFixed(1) + "," + base]).join(" ") }, canvas);
    svg("polyline", { class: "ar-gap", points: edge((s) => yA(s.sold)).join(" ") }, canvas);

    // The rate line breaks where there is no reading, so a gap is not drawn as a drop to zero.
    let run = [];
    const runs = [run];
    for (const s of list) {
      if (s.rate === null) {
        if (run.length) runs.push((run = []));
      } else run.push(x(s.t).toFixed(1) + "," + yB(s.rate).toFixed(1));
    }
    for (const points of runs) if (points.length > 1) svg("polyline", { class: "ln-rate", points: points.join(" ") }, canvas);
    const end = list[list.length - 1];
    if (end.rate !== null) svg("circle", { class: "dot-rate", cx: x(end.t), cy: yB(end.rate), r: 4 }, canvas);

    if (cursor !== null) {
      const s = list[nearest(cursor)];
      const cx = x(s.t);
      svg("line", { class: "xhair", x1: cx, x2: cx, y1: A_TOP, y2: B_TOP + B_H }, canvas);
      svg("circle", { class: "dot-held", cx, cy: yA(s.sold + s.held), r: 4 }, canvas);
      svg("circle", { class: "dot-sold", cx, cy: yA(s.sold), r: 4 }, canvas);
      if (s.rate !== null) svg("circle", { class: "dot-rate", cx, cy: yB(s.rate), r: 4 }, canvas);
      showTip(s, cx);
    } else tip.hidden = true;
  }

  function row(key, name, value) {
    const line = html("div", "tip-row");
    line.appendChild(html("span", "tip-key " + key));
    line.appendChild(html("span", "tip-name", name));
    line.appendChild(html("strong", "tip-value", value));
    return line;
  }

  function showTip(s, cx) {
    tip.replaceChildren(html("div", "tip-time", Math.round(s.t * 10) / 10 + " s into the rush"),
      row("k-sold", "Sold", whole(s.sold)), row("k-held", "Held", whole(s.held)),
      row("k-rate", "Accepted per second", rateText(s.rate)));
    tip.hidden = false;
    const w = tip.offsetWidth;
    tip.style.left = Math.max(4, cx + 14 + w > width ? cx - 14 - w : cx + 14) + "px";
  }

  function tellStatus() {
    if (cursor === null || model.samples.length === 0) return;
    const s = model.samples[nearest(cursor)];
    status.textContent = "At " + Math.round(s.t) + " s: " + whole(s.sold) + " sold, " + whole(s.held) + " held, "
      + (s.rate === null ? "accepted orders per second not available." : rateText(s.rate) + " accepted orders per second.");
  }

  function pointAt(event) {
    if (!geometry) return;
    const box = canvas.getBoundingClientRect();
    const px = event.clientX - box.left;
    cursor = Math.min(geometry.tMax, Math.max(geometry.tMin, geometry.tMin + ((px - PAD_L) / geometry.plotW) * (geometry.tMax - geometry.tMin)));
    draw();
    tellStatus();
  }

  wrap.addEventListener("pointermove", pointAt);
  wrap.addEventListener("pointerdown", pointAt);
  wrap.addEventListener("pointerleave", () => {
    if (document.activeElement !== wrap) {
      cursor = null;
      draw();
    }
  });
  wrap.addEventListener("focus", () => {
    if (cursor === null && model.samples.length) cursor = model.samples[model.samples.length - 1].t;
    draw();
    tellStatus();
  });
  wrap.addEventListener("blur", () => {
    cursor = null;
    draw();
  });
  wrap.addEventListener("keydown", (event) => {
    const list = model.samples;
    if (list.length === 0) return;
    let at = cursor === null ? list.length - 1 : nearest(cursor);
    const jump = Math.max(1, Math.round(list.length / 20));
    if (event.key === "ArrowLeft") at -= event.shiftKey ? jump : 1;
    else if (event.key === "ArrowRight") at += event.shiftKey ? jump : 1;
    else if (event.key === "Home") at = 0;
    else if (event.key === "End") at = list.length - 1;
    else if (event.key === "Escape") {
      cursor = null;
      draw();
      return;
    } else return;
    event.preventDefault();
    cursor = list[Math.min(list.length - 1, Math.max(0, at))].t;
    draw();
    tellStatus();
  });

  new ResizeObserver(() => {
    const moved = Math.abs(wrap.clientWidth - width) > 1 || Math.abs(wrap.clientHeight - height) > 1;
    if (moved && wrap.clientWidth > 0) draw();
  }).observe(wrap);

  function fillTable() {
    const list = model.samples;
    const picks = [];
    const every = Math.max(1, Math.ceil(list.length / 24));
    for (let i = 0; i < list.length; i += every) picks.push(list[i]);
    if (list.length && picks[picks.length - 1] !== list[list.length - 1]) picks.push(list[list.length - 1]);
    const table = document.createElement("table");
    const head = table.createTHead().insertRow();
    for (const name of ["Seconds", "Sold", "Held", "Accepted orders per second"]) {
      const th = html("th", name === "Seconds" ? "" : "n", name);
      th.scope = "col";
      head.appendChild(th);
    }
    const body = table.createTBody();
    for (const s of picks) {
      const tr = body.insertRow();
      tr.appendChild(html("th", "", String(Math.round(s.t * 10) / 10))).scope = "row";
      tr.appendChild(html("td", "n", whole(s.sold)));
      tr.appendChild(html("td", "n", whole(s.held)));
      tr.appendChild(html("td", "n", rateText(s.rate)));
    }
    tableHost.replaceChildren(table);
  }
  details.addEventListener("toggle", () => {
    if (details.open) fillTable();
  });

  return {
    update(next) {
      model = next;
      wrap.hidden = model.samples.length < 2;
      note.hidden = model.samples.length === 0;
      details.hidden = model.samples.length < 2;
      const text = summary(model);
      wrap.setAttribute("aria-label", text + " Use the left and right arrow keys to read each moment.");
      note.textContent = text + (model.samples.length > 1 ? " Drawn from the snapshots this page received since it opened." : model.samples.length === 1 ? " There is no history to draw: this page opened after the rush ended, or just as it began." : "");
      draw();
      if (details.open) fillTable();
    },
  };
}

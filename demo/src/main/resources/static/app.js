"use strict";

const $ = (id) => document.getElementById(id);

const PHASES = [
  ["scheduled", "Not arrived yet"],
  ["queued", "In waiting room"],
  ["ordering", "Ordering"],
  ["paying", "Paying"],
  ["done", "Got tickets"],
  ["left", "Left, no tickets"],
];
// Plain words for the order statuses, short enough for a narrow column; the status itself is in the row's tooltip for
// anyone matching it to the API.
const ORDER_LABELS = {
  PENDING: "Waiting for answer", HELD: "Held, not paid", PAYING: "Paying", PAYMENT_CHECKING: "Checking payment",
  CONFIRMING: "Confirming", CONFIRMED: "Paid, confirmed", PAYMENT_FAILED: "Payment failed", REFUND_PENDING: "Refunding",
  REFUNDED: "Refunded", EXPIRED: "Hold expired", SOLD_OUT: "Sold out", FAILED: "Failed",
};
const KINDS = { rush: "Rush", room: "Room", service: "Service", "sold-out": "Sold out", promise: "Promise", error: "Error" };
const ORDER_STATUS_ORDER = ["PENDING", "HELD", "PAYING", "PAYMENT_CHECKING", "CONFIRMING", "CONFIRMED", "PAYMENT_FAILED",
  "REFUND_PENDING", "REFUNDED", "EXPIRED", "SOLD_OUT", "FAILED"];

let lastSnapshot = null;
let formFilled = false;
let starting = false;
// The visitor's own tickets as [{ categoryId, sold, held }], from the Buy it yourself panel.
let mine = [];
let maxTickets = 4;
let followSeconds = null;
let buy = null;

function text(parent, tag, value, className) {
  const node = document.createElement(tag);
  node.textContent = value;
  if (className) node.className = className;
  parent.appendChild(node);
  return node;
}

function clear(node) {
  while (node.firstChild) node.removeChild(node.firstChild);
}

function time(ms) {
  return new Date(ms).toTimeString().slice(0, 8);
}

function seconds(ms) {
  return Math.max(0, Math.round(ms / 1000));
}

function mmss(totalSeconds) {
  const whole = Math.max(0, Math.floor(totalSeconds));
  return Math.floor(whole / 60) + ":" + String(whole % 60).padStart(2, "0");
}

function fmt(n) {
  return Math.round(n).toLocaleString("en-US");
}

function percent(part, whole) {
  return whole > 0 ? Math.round((part / whole) * 100) : 0;
}

const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");

/** Sets a live number and flashes it once when it changed, so the eye finds what moved. The first value is not a change. */
function setNum(node, value) {
  const next = String(value);
  if (node.textContent === next) return;
  const first = node.textContent === "";
  node.textContent = next;
  const now = performance.now();
  // A number that changes every tick would flash all the time; one flash per 1.5 s is enough to find it.
  if (!first && !reducedMotion.matches && node.animate && now - (node.flashedAt || 0) > 1500) {
    node.flashedAt = now;
    node.animate([{ backgroundColor: "var(--flash)" }, { backgroundColor: "transparent" }], { duration: 700, easing: "ease-out" });
  }
}

/** Fills a proportional bar from parts [{ cls, n }]. Spans are reused so a width change eases instead of jumping. */
function renderBar(node, parts) {
  const key = parts.map((part) => part.cls).join(",");
  if (node.dataset.key !== key) {
    clear(node);
    for (const part of parts) text(node, "span", "", part.cls);
    node.dataset.key = key;
  }
  parts.forEach((part, i) => {
    const span = node.children[i];
    span.style.flexGrow = String(part.n);
    span.style.display = part.n > 0 ? "" : "none";
  });
}

/* Form */

async function loadConfig() {
  fillForm(await (await fetch("/api/config")).json());
}

function fillForm(config) {
  const { defaults, limits } = config;
  $("f-buyers").value = defaults.buyers;
  $("f-tickets").value = defaults.tickets;
  $("f-bots").value = defaults.bots;
  $("f-admit").value = defaults.admitRate;
  $("f-room").checked = defaults.waitingRoom;
  $("f-buyers").max = limits.buyers;
  $("f-tickets").max = limits.tickets;
  $("f-bots").max = limits.bots;
  $("f-admit").max = limits.admitRate;
  $("r-buyers").textContent = $("f-buyers").min + " to " + limits.buyers;
  $("r-tickets").textContent = $("f-tickets").min + " to " + limits.tickets;
  $("r-bots").textContent = $("f-bots").min + " to " + limits.bots;
  $("r-admit").textContent = $("f-admit").min + " to " + limits.admitRate;
  rampSeconds = defaults.rampSeconds;
  if (config.maxTicketsPerOrder) {
    maxTickets = config.maxTicketsPerOrder;
    if (buy) buy.setMaxTickets(maxTickets);
  }
  if (config.followSeconds) {
    followSeconds = config.followSeconds;
    if (buy) buy.setFollowSeconds(followSeconds);
  }
  formFilled = true;
  syncAdmit();
}

let rampSeconds = 10;

function syncAdmit() {
  $("f-admit").disabled = !$("f-room").checked;
}

// kind is "ok", "busy" or "error"; true means error, for older callers.
function message(value, kind, id = "form-message") {
  const node = $(id);
  const name = kind === true ? "error" : kind || "";
  node.textContent = "";
  node.className = value && name ? "message " + name : "message";
  // Emptied and measured first, so the fade-in runs again when a message replaces another one.
  void node.offsetWidth;
  node.textContent = value;
}

// The demo service wants its token cookie echoed in a header on every POST; the cookie arrives with this very page.
function csrf() {
  const match = document.cookie.split("; ").find((part) => part.startsWith("XSRF-TOKEN="));
  return match ? decodeURIComponent(match.slice("XSRF-TOKEN=".length)) : "";
}

async function post(url, body) {
  const response = await fetch(url, {
    method: "POST",
    headers: { "X-XSRF-TOKEN": csrf(), ...(body ? { "Content-Type": "application/json" } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  let detail = "";
  if (!response.ok) {
    try {
      const problem = await response.json();
      detail = problem.detail || problem.message || "";
    } catch (e) {
      detail = "";
    }
    throw new Error(detail || "The demo answered " + response.status + ".");
  }
  return response.json();
}

// Start rush and Stop rush. With ?fixture there is no demo service, so fixture.js answers them instead.
let rushApi = {
  start: (request) => post("/api/rush", request),
  stop: () => post("/api/rush/stop"),
};

$("rush-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  if (!formFilled) return;
  message("Starting the rush.", "busy");
  const startHadFocus = document.activeElement === $("start");
  starting = true;
  $("start").disabled = true;
  $("start").textContent = "Starting";
  $("start").setAttribute("aria-busy", "true");
  let started = false;
  try {
    await rushApi.start({
      buyers: Number($("f-buyers").value),
      tickets: Number($("f-tickets").value),
      bots: Number($("f-bots").value),
      waitingRoom: $("f-room").checked,
      admitRate: Number($("f-admit").value),
      rampSeconds,
    });
    message("Rush started.", "ok");
    started = true;
  } catch (error) {
    message(error.message, "error");
  }
  starting = false;
  $("start").textContent = "Start rush";
  $("start").removeAttribute("aria-busy");
  $("start").disabled = false;
  if (lastSnapshot) renderControls(lastSnapshot);
  // The disabled button drops focus to <body>. After a real start the heading takes it, so the next Tab reaches Stop rush.
  const stillLost = document.activeElement === document.body || document.activeElement === $("start");
  if (startHadFocus && stillLost) (started || $("start").disabled ? $("controls-h") : $("start")).focus();
});

$("stop").addEventListener("click", async () => {
  message("Stopping the rush.", "busy");
  $("stop").disabled = true;
  $("stop").textContent = "Stopping";
  $("stop").setAttribute("aria-busy", "true");
  try {
    const result = await rushApi.stop();
    message(result.stopped ? "Rush stopped." : "No rush is running.", "ok");
  } catch (error) {
    message(error.message, "error");
  }
  $("stop").textContent = "Stop rush";
  $("stop").removeAttribute("aria-busy");
  if (lastSnapshot) renderControls(lastSnapshot);
});

$("f-room").addEventListener("change", syncAdmit);

/* Tabs */

const tabs = [$("tab-tiles"), $("tab-stadium")];
// The 3D code and Three.js load the first time the Stadium tab opens, so the page stays light until then.
let stadium = null;
let stadiumLoading = false;

function ticketsView(s) {
  return { status: s.inventory.status, reason: s.inventory.reason, idle: s.rush.state === "idle", stands: s.inventory.data, mine };
}

function mineIn(id) {
  let sold = 0;
  let held = 0;
  for (const m of mine) {
    if (m.categoryId === id) {
      sold += m.sold;
      held += m.held;
    }
  }
  return { sold, held };
}

/* Buy it yourself */

function startBuy(api, simulated) {
  import("./buy.js").then((module) => {
    buy = module.mount({ api, simulated, maxTickets, followSeconds, onMine: setMine });
    if (lastSnapshot) buy.update(lastSnapshot);
  }).catch(() => {
    $("buy-state").textContent = "The Buy it yourself panel could not load.";
  });
}

function setMine(list) {
  mine = list;
  for (const node of document.querySelectorAll(".yours-key")) node.hidden = mine.length === 0;
  if (lastSnapshot) {
    renderStands(lastSnapshot);
    if (stadium) stadium.update(ticketsView(lastSnapshot));
  }
}

async function openStadium() {
  if (stadium) {
    stadium.setActive(true);
    return;
  }
  if (stadiumLoading) return;
  stadiumLoading = true;
  try {
    const module = await import("./stadium.js");
    stadium = module.mount();
    if (lastSnapshot) stadium.update(ticketsView(lastSnapshot));
    stadium.setActive(tabs[1].getAttribute("aria-selected") === "true");
  } catch (error) {
    $("stadium-fallback").hidden = false;
    $("stadium-state").hidden = true;
    $("stadium-key").hidden = true;
  }
  stadiumLoading = false;
}

function selectTab(selected) {
  for (const tab of tabs) {
    const on = tab === selected;
    tab.setAttribute("aria-selected", String(on));
    tab.tabIndex = on ? 0 : -1;
    const panel = $(tab.getAttribute("aria-controls"));
    const wasHidden = panel.hidden;
    panel.hidden = !on;
    // A fade on the panel that appears, so a switch is seen; the class is removed when the animation ends.
    if (on && wasHidden) {
      panel.classList.add("enter");
      panel.addEventListener("animationend", () => panel.classList.remove("enter"), { once: true });
    }
  }
  if (selected === tabs[1]) openStadium();
  else if (stadium) stadium.setActive(false);
}
tabs.forEach((tab, index) => {
  tab.addEventListener("click", () => selectTab(tab));
  tab.addEventListener("keydown", (event) => {
    if (event.key !== "ArrowRight" && event.key !== "ArrowLeft") return;
    const next = tabs[(index + (event.key === "ArrowRight" ? 1 : tabs.length - 1)) % tabs.length];
    selectTab(next);
    next.focus();
  });
});

/* Rendering */

function renderControls(s) {
  const running = s.rush.state === "running";
  $("start").disabled = running || starting;
  $("stop").disabled = !running || $("stop").getAttribute("aria-busy") === "true";
  const line = $("run-line");
  if (s.rush.state === "idle") {
    line.textContent = "No rush yet.";
    return;
  }
  const end = s.rush.endedAt || s.at;
  const how = running ? "Running for " : s.rush.state === "stopped" ? "Stopped after " : "Finished after ";
  line.textContent = how + seconds(end - s.rush.startedAt) + " s. " + s.rush.buyers + " buyers, " + s.rush.tickets
    + " tickets, " + s.rush.bots + " bots, waiting room " + (s.rush.waitingRoom ? "on at " + s.rush.admitRate + " per second" : "off") + ".";
}

// The text last put in #rush-live for the rush that ended, so a snapshot every 500 ms writes it only when it changes.
// null while a rush runs. The first snapshot after loading counts as already heard: a rush that ended earlier is not news.
let ended = null;
let sawSnapshot = false;

function endedText(s) {
  const stopped = s.rush.state === "stopped";
  let words = (stopped ? "Rush stopped after " : "Rush finished after ") + seconds((s.rush.endedAt || s.at) - s.rush.startedAt) + " s.";
  const all = s.promises;
  if (all.length === 0) return words;
  const failed = all.filter((p) => p.status === "fail");
  const waiting = all.filter((p) => p.status === "pending");
  words += " Promises: " + (all.length - failed.length - waiting.length) + " of " + all.length + " pass";
  if (failed.length > 0) words += ", " + failed.length + " failed (" + failed.map((p) => p.number + ". " + p.title).join(", ") + ")";
  if (waiting.length > 0) words += ", " + waiting.length + " still being checked";
  return words + ".";
}

function announceEnd(s) {
  if (s.rush.state === "running" || s.rush.state === "idle") {
    ended = null;
    sawSnapshot = true;
    return;
  }
  const words = endedText(s);
  if (words !== ended) {
    if (sawSnapshot) $("rush-live").textContent = words;
    ended = words;
  }
  sawSnapshot = true;
}

const standNodes = new Map();
// A stand shows at most about this many tiles; a bigger one draws one tile for several tickets.
const TILE_CAP = 120;

function tileUnit(stands) {
  let biggest = 0;
  for (const stand of stands) biggest = Math.max(biggest, stand.total);
  return biggest > TILE_CAP ? Math.ceil(biggest / TILE_CAP) : 1;
}

/** How many leading tiles are mostly sold, and how many are mostly sold or held. A tile takes the state of at least half its tickets. */
function tileCuts(total, sold, held, unit) {
  const tiles = Math.ceil(total / unit);
  let soldTiles = 0;
  let heldEnd = 0;
  for (let j = 0; j < tiles; j++) {
    const lo = j * unit;
    const size = Math.min(total, lo + unit) - lo;
    const soldIn = Math.max(0, Math.min(sold, lo + size) - lo);
    const busyIn = Math.max(0, Math.min(sold + held, lo + size) - lo);
    if (soldIn * 2 >= size) soldTiles = j + 1;
    if (busyIn * 2 >= size) heldEnd = j + 1;
  }
  return { soldTiles, heldEnd: Math.max(soldTiles, heldEnd) };
}

function renderStands(s) {
  const state = $("tiles-state");
  const holder = $("stands");
  if (s.inventory.status === "none") {
    state.hidden = false;
    state.textContent = s.rush.state === "idle" ? "No rush yet. Start one to see its tickets." : "Reading the tickets from Inventory.";
    clear(holder);
    delete holder.dataset.key;
    standNodes.clear();
    $("tile-scale").hidden = true;
    return;
  }
  if (s.inventory.status === "unavailable") {
    state.hidden = false;
    state.textContent = "Inventory is not answering (" + s.inventory.reason + "). The tiles show the last counts until it does.";
    return;
  }
  state.hidden = true;
  const stands = s.inventory.data;
  const unit = tileUnit(stands);
  const key = unit + "|" + stands.map((x) => x.id + ":" + x.total).join(",");
  if (holder.dataset.key !== key) {
    clear(holder);
    standNodes.clear();
    holder.dataset.key = key;
    for (const stand of stands) {
      const section = document.createElement("section");
      section.className = "stand";
      const heading = document.createElement("h3");
      text(heading, "strong", stand.name);
      const counts = text(heading, "span", "");
      const bar = document.createElement("div");
      bar.className = "seg";
      bar.setAttribute("role", "presentation");
      const grid = document.createElement("div");
      grid.className = "stand-tiles";
      const tiles = [];
      for (let i = 0; i < Math.ceil(stand.total / unit); i++) {
        const tile = document.createElement("span");
        tile.className = "tile available";
        grid.appendChild(tile);
        tiles.push(tile);
      }
      section.append(heading, bar, grid);
      holder.appendChild(section);
      standNodes.set(stand.id, { counts, bar, tiles });
    }
  }
  const scale = $("tile-scale");
  scale.hidden = unit === 1;
  if (unit > 1) {
    scale.textContent = "One tile is " + unit + " tickets and shows what most of them are. The bar counts every ticket.";
  }
  for (const stand of stands) {
    const node = standNodes.get(stand.id);
    const sold = stand.sold;
    const held = stand.held;
    // Inventory does not pick seats: the visitor's tickets are drawn as the last of the sold or held tiles.
    const yours = mineIn(stand.id);
    const yoursSold = Math.min(yours.sold, sold);
    const yoursHeld = Math.min(yours.held, held);
    const ofYours = [];
    if (yoursSold > 0) ofYours.push(yoursSold + " sold");
    if (yoursHeld > 0) ofYours.push(yoursHeld + " held");
    node.counts.textContent = fmt(stand.sold) + " sold (" + percent(sold, stand.total) + "%), " + fmt(stand.held) + " held, "
      + fmt(stand.available) + " available of " + fmt(stand.total) + (ofYours.length ? ". Yours: " + ofYours.join(", ") + "." : "");
    renderBar(node.bar, [{ cls: "s-sold", n: sold }, { cls: "s-held", n: held }, { cls: "s-track", n: Math.max(0, stand.total - sold - held) }]);
    const cuts = tileCuts(stand.total, sold, held, unit);
    const ownSold = Math.ceil(yoursSold / unit);
    const ownHeld = Math.ceil(yoursHeld / unit);
    node.tiles.forEach((tile, i) => {
      const wanted = i < cuts.soldTiles ? (i >= cuts.soldTiles - ownSold ? "yours-sold" : "sold")
        : i < cuts.heldEnd ? (i >= cuts.heldEnd - ownHeld ? "yours-held" : "held") : "available";
      if (tile.dataset.state !== wanted) {
        tile.dataset.state = wanted;
        tile.className = "tile " + wanted;
      }
    });
  }
}

/**
 * Rows of label and count that are updated in place, so a count that changes can flash. Each item is { key, label, value, cls }:
 * cls adds a colour swatch that matches the bar above, and `of` (a total) adds a share.
 */
function keyedRows(body, items, emptyText, of) {
  if (items.length === 0) {
    clear(body);
    delete body.dataset.keys;
    const tr = document.createElement("tr");
    const td = text(tr, "td", emptyText, "muted");
    td.colSpan = 2;
    body.appendChild(tr);
    return;
  }
  if (!body.dataset.keys) clear(body);
  const known = new Map();
  for (const tr of Array.from(body.rows)) known.set(tr.dataset.key, tr);
  const seen = new Set();
  for (const item of items) {
    seen.add(item.key);
    let tr = known.get(item.key);
    if (!tr) {
      tr = document.createElement("tr");
      tr.dataset.key = item.key;
      const label = document.createElement("td");
      if (item.cls) text(label, "span", "", "swatch " + item.cls);
      label.appendChild(document.createTextNode(item.label));
      label.title = item.title ? item.label + " (" + item.title + ")" : item.label;
      const value = document.createElement("td");
      value.className = "n";
      text(value, "span", "", "num");
      text(value, "span", "", "pct");
      tr.append(label, value);
    }
    const cell = tr.lastChild;
    setNum(cell.firstChild, fmt(item.value));
    cell.lastChild.textContent = of ? percent(item.value, of) + "%" : "";
    body.appendChild(tr);
  }
  for (const [key, tr] of known) if (!seen.has(key)) tr.remove();
  body.dataset.keys = "1";
}

// Leaving without tickets is grey, not red: in a rush with more buyers than tickets most buyers leave because the tickets ran
// out, which is the system working. Red is kept for failures, and Orders by status says which it was.
const PHASE_CLASS = { scheduled: "s-1", queued: "s-2", ordering: "s-3", paying: "s-4", done: "s-sold", left: "s-gray" };
const ORDER_CLASS = { CONFIRMED: "s-sold", PENDING: "s-held", HELD: "s-held", PAYING: "s-held", PAYMENT_CHECKING: "s-held",
  CONFIRMING: "s-held", PAYMENT_FAILED: "s-danger", FAILED: "s-danger" };

function renderBuyers(s) {
  const phases = s.buyers.phases;
  const phaseItems = PHASES.filter(([key]) => key in phases).map(([key, label]) => ({ key, label, value: phases[key], cls: PHASE_CLASS[key] }));
  const phaseTotal = phaseItems.reduce((n, item) => n + item.value, 0);
  keyedRows($("phase-rows"), phaseItems, "No rush yet.", phaseTotal);
  renderBar($("phase-bar"), phaseItems.map((item) => ({ cls: item.cls, n: item.value })));
  const by = s.orders.byStatus;
  const known = ORDER_STATUS_ORDER.filter((k) => k in by);
  const others = Object.keys(by).filter((k) => !ORDER_STATUS_ORDER.includes(k));
  const orderItems = known.concat(others).map((k) => ({ key: k, label: ORDER_LABELS[k] || k, title: k, value: by[k], cls: ORDER_CLASS[k] || "s-gray" }));
  const orderTotal = orderItems.reduce((n, item) => n + item.value, 0);
  renderBar($("order-bar"), orderItems.map((item) => ({ cls: item.cls, n: item.value })));
  keyedRows($("order-rows"), orderItems, "No orders yet.", orderTotal);
  const visitor = s.orders.visitor;
  const apart = visitor && visitor.tracked > 0
    ? " Orders from Buy it yourself are counted apart: " + visitor.tracked + (visitor.tracked === 1 ? " order, " : " orders, ")
      + visitor.confirmedTickets + (visitor.confirmedTickets === 1 ? " ticket" : " tickets") + " confirmed to you."
    : "";
  // These buyers never placed an order, so they are not a row of the order table, whose shares are of orders.
  const queue = s.orders.soldOutInQueue > 0
    ? " Another " + fmt(s.orders.soldOutInQueue) + " buyers were told sold out while still in the waiting room, so they never placed an order."
    : "";
  $("orders-note").textContent = s.rush.state === "idle" ? "" : fmt(s.orders.confirmedTickets) + " of " + fmt(s.rush.tickets)
    + " tickets confirmed to the simulated buyers and bots." + queue + apart;
}

// Built once and updated in place, so an open "Rule checked" stays open.
const promiseNodes = new Map();

function renderPromises(s) {
  const list = $("promise-list");
  $("promises-state").hidden = s.promises.length > 0;
  for (const promise of s.promises) {
    let node = promiseNodes.get(promise.number);
    if (!node) {
      const item = document.createElement("li");
      item.className = "promise";
      const head = document.createElement("div");
      head.className = "promise-head";
      const title = text(head, "strong", promise.number + ". " + promise.title);
      const state = text(head, "span", "", "state");
      const detail = text(item, "p", "", "promise-detail");
      const details = document.createElement("details");
      text(details, "summary", "Rule checked");
      const rule = text(details, "p", "");
      item.append(head, detail, details);
      list.appendChild(item);
      node = { title, state, detail, rule };
      promiseNodes.set(promise.number, node);
    }
    node.state.textContent = promise.status.toUpperCase();
    node.state.className = "state " + promise.status;
    node.detail.textContent = promise.detail;
    node.rule.textContent = promise.rule;
  }
}

function renderRoom(s) {
  const state = $("room-state");
  const numbers = $("room-numbers");
  const room = s.room;
  if (room.status !== "ok") {
    numbers.hidden = true;
    state.hidden = false;
    if (room.status === "unavailable") state.textContent = "The gateway's room status is not answering (" + room.reason + ").";
    else if (s.rush.state === "idle") state.textContent = "Off until a rush with the waiting room starts.";
    else if (!s.rush.waitingRoom) state.textContent = "Off for this rush.";
    else state.textContent = "Closed. The rush is over.";
    return;
  }
  state.hidden = true;
  numbers.hidden = false;
  const data = [["Letting in per second", room.data.rate], ["Waiting in line", room.data.queued],
    ["Let in, token still valid", room.data.admitted], ["Sold out", room.data.soldOut ? "yes" : "no"]];
  if (numbers.children.length !== data.length * 2) {
    clear(numbers);
    for (const [label] of data) {
      text(numbers, "dt", label);
      text(text(numbers, "dd", ""), "span", "", "num");
    }
  }
  data.forEach(([, value], i) => setNum(numbers.children[i * 2 + 1].firstChild, String(value)));
}

// A 403 is the room turning a bot away, the outcome the room is for, so it is grey; red is for no answer, a real failure.
const GATEWAY_COLUMNS = [["accepted", "s-sold"], ["limited", "s-held"], ["forbidden", "s-gray"], ["noAnswer", "s-danger"]];
const gatewayNodes = new Map();

function renderGateway(s) {
  const body = $("gateway-rows");
  const g = s.gateway;
  const note = $("gateway-metrics");
  const bars = $("gateway-bars");
  if (!g.buyerOrders) {
    clear(body);
    gatewayNodes.clear();
    clear(bars);
    const tr = document.createElement("tr");
    const td = text(tr, "td", "No rush yet.", "muted");
    td.colSpan = 5;
    body.appendChild(tr);
    note.textContent = "";
    bars.hidden = true;
    for (const node of document.querySelectorAll(".lat")) node.hidden = true;
    $("gateway-lat-note").hidden = true;
    return;
  }
  const latency = s.latency;
  const senders = [["buyers", "Buyers", g.buyerOrders, latency && latency.buyers], ["bots", "Bots", g.botOrders, latency && latency.bots]];
  const you = g.visitorOrders;
  if (you && you.accepted + you.limited + you.forbidden + you.unavailable + you.other > 0) senders.push(["you", "You", you, null]);
  const hasLatency = Boolean(latency);
  for (const node of document.querySelectorAll("th.lat")) node.hidden = !hasLatency;
  $("gateway-lat-note").hidden = !hasLatency;
  if (gatewayNodes.size === 0) clear(body);
  bars.hidden = false;
  const keep = new Set();
  for (const [id, label, v, lat] of senders) {
    keep.add(id);
    const counts = { accepted: v.accepted, limited: v.limited, forbidden: v.forbidden, noAnswer: v.unavailable + v.other };
    let node = gatewayNodes.get(id);
    if (!node) {
      node = { cells: {}, bar: document.createElement("div"), item: document.createElement("li") };
      const tr = document.createElement("tr");
      text(tr, "th", label).scope = "row";
      for (const [name] of GATEWAY_COLUMNS) node.cells[name] = text(text(tr, "td", "", "n"), "span", "", "num");
      for (const name of ["p50", "p95", "max"]) {
        const td = text(tr, "td", "", "n lat");
        node.cells[name] = text(td, "span", "", "num");
      }
      node.tr = tr;
      node.bar.className = "seg";
      node.bar.setAttribute("role", "presentation");
      text(node.item, "strong", label);
      node.item.appendChild(node.bar);
      gatewayNodes.set(id, node);
    }
    body.appendChild(node.tr);
    bars.appendChild(node.item);
    for (const [name] of GATEWAY_COLUMNS) setNum(node.cells[name], fmt(counts[name]));
    renderBar(node.bar, GATEWAY_COLUMNS.map(([name, cls]) => ({ cls, n: counts[name] })));
    const l = lat && lat.count > 0 ? lat : null;
    for (const name of ["p50", "p95", "max"]) {
      node.cells[name].parentNode.hidden = !hasLatency;
      setNum(node.cells[name], l && l[name] !== null && l[name] !== undefined ? fmt(l[name]) + " ms" : "none");
    }
  }
  for (const [id, node] of gatewayNodes) {
    if (!keep.has(id)) {
      node.tr.remove();
      node.item.remove();
      gatewayNodes.delete(id);
    }
  }
  if (g.metrics.status === "ok") {
    const m = g.metrics.data;
    note.textContent = "Gateway's own counters " + (m.sinceRushStart ? "since the rush began" : "since the gateway started") + ": "
      + fmt(m.rateLimited) + " limited, " + fmt(m.tokenRefused) + " refused for a missing or bad pass, " + fmt(m.joined) + " joined the room, "
      + fmt(m.admitted) + " let in.";
  } else {
    note.textContent = "The gateway's own counters are not answering (" + g.metrics.reason + ").";
  }
  note.title = note.textContent;
}

async function serviceAction(name, action, button) {
  const label = button.textContent;
  button.disabled = true;
  button.textContent = action === "kill" ? "Killing" : "Starting";
  button.setAttribute("aria-busy", "true");
  message((action === "kill" ? "Sending SIGKILL to " : "Starting ") + name + ".", "busy", "service-message");
  try {
    await post("/api/services/" + name + "/" + action);
    message(action === "kill" ? "Sent SIGKILL to " + name + "." : "Started " + name + ".", "ok", "service-message");
  } catch (error) {
    message(name + ": " + error.message, "error", "service-message");
  }
  button.textContent = label;
  button.removeAttribute("aria-busy");
}

// Built once per service and updated in place, so a button keeps focus while the numbers change.
const serviceNodes = new Map();

function buildService(service) {
  const item = document.createElement("li");
  item.className = "service";
  const name = document.createElement("span");
  name.className = "name";
  const dot = document.createElement("span");
  name.append(dot, service.name);
  item.appendChild(name);
  const node = { item, dot, info: document.createElement("span") };
  if (service.controllable) {
    const buttons = document.createElement("span");
    buttons.className = "buttons";
    node.kill = text(buttons, "button", "Kill", "danger");
    node.kill.type = "button";
    node.kill.setAttribute("aria-label", "Kill " + service.name);
    node.kill.addEventListener("click", () => serviceAction(service.name, "kill", node.kill));
    node.start = text(buttons, "button", "Start");
    node.start.type = "button";
    node.start.setAttribute("aria-label", "Start " + service.name);
    node.start.addEventListener("click", () => serviceAction(service.name, "start", node.start));
    item.appendChild(buttons);
  }
  node.info.className = "info";
  item.appendChild(node.info);
  return node;
}

function renderServices(s) {
  const list = $("service-list");
  const state = $("services-state");
  if (s.services.status !== "ok") {
    state.hidden = false;
    state.textContent = "Docker and the metrics are not answering (" + s.services.reason + ").";
    return;
  }
  state.hidden = true;
  for (const service of s.services.data) {
    let node = serviceNodes.get(service.name);
    if (!node) {
      node = buildService(service);
      serviceNodes.set(service.name, node);
      list.appendChild(node.item);
    }
    const running = service.state === "running";
    node.dot.className = "dot " + (running ? "running" : service.state ? "down" : "");
    if (node.kill) {
      node.kill.disabled = !running;
      node.start.disabled = running || service.state === "missing";
    }
    const bits = [];
    if (service.state) bits.push("container " + service.state);
    if (service.responding === true) bits.push("answering");
    if (service.responding === false) bits.push("not answering");
    for (const [label, value] of Object.entries(service.numbers)) bits.push(label + " " + value);
    node.info.textContent = bits.join(", ");
    node.info.title = node.info.textContent;
    node.info.hidden = bits.length === 0;
  }
}

let eventsKey = "";
let eventFilter = "all";
const chipNodes = new Map();

function eventFilters(s) {
  const holder = $("event-filters");
  const counts = new Map();
  for (const event of s.events) counts.set(event.kind, (counts.get(event.kind) || 0) + 1);
  const kinds = Object.keys(KINDS).filter((k) => counts.has(k)).concat([...counts.keys()].filter((k) => !(k in KINDS)));
  if (eventFilter !== "all" && !counts.has(eventFilter)) eventFilter = "all";
  holder.hidden = s.events.length === 0;
  const wanted = ["all"].concat(kinds);
  for (const [kind, node] of chipNodes) {
    if (!wanted.includes(kind)) {
      node.button.remove();
      chipNodes.delete(kind);
    }
  }
  for (const kind of wanted) {
    let node = chipNodes.get(kind);
    if (!node) {
      const button = document.createElement("button");
      button.type = "button";
      text(button, "span", kind === "all" ? "All" : KINDS[kind] || kind);
      const count = text(button, "span", "", "count");
      button.addEventListener("click", () => {
        eventFilter = kind;
        if (lastSnapshot) renderEvents(lastSnapshot);
      });
      node = { button, count };
      chipNodes.set(kind, node);
    }
    node.count.textContent = String(kind === "all" ? s.events.length : counts.get(kind));
    node.button.setAttribute("aria-pressed", String(kind === eventFilter));
    if (holder.children[wanted.indexOf(kind)] !== node.button) holder.insertBefore(node.button, holder.children[wanted.indexOf(kind)] || null);
  }
}

function renderEvents(s) {
  eventFilters(s);
  const list = $("event-list");
  const key = eventFilter + JSON.stringify(s.events);
  if (key === eventsKey) return;
  eventsKey = key;
  clear(list);
  $("events-state").hidden = s.events.length > 0;
  for (const event of s.events) {
    if (eventFilter !== "all" && event.kind !== eventFilter) continue;
    const item = document.createElement("li");
    text(item, "span", time(event.at));
    const failed = event.kind === "promise" && event.text.includes("FAIL");
    text(item, "span", KINDS[event.kind] || event.kind, "kind k-" + (failed ? "promise-fail" : event.kind));
    text(item, "span", event.text);
    list.appendChild(item);
  }
}

/* History of the running rush, built from the snapshots this page receives. */

const WINDOW_SECONDS = 4;
const MAX_SAMPLES = 2400;
let history = { key: null, samples: [], soldOutAt: null };
let timeline = null;
let timelineLoading = false;

function acceptedOf(s) {
  const g = s.gateway;
  return g && g.buyerOrders && g.botOrders ? g.buyerOrders.accepted + g.botOrders.accepted : null;
}

function track(s) {
  if (s.rush.state === "idle") {
    history = { key: null, samples: [], soldOutAt: null };
    return;
  }
  const key = s.rush.id + ":" + s.rush.startedAt;
  if (key !== history.key) history = { key, samples: [], soldOutAt: null };
  const list = history.samples;
  const last = list.length ? list[list.length - 1] : null;
  const end = s.rush.endedAt || null;
  const t = Math.max(0, ((end !== null ? Math.min(s.at, end) : s.at) - s.rush.startedAt) / 1000);
  let sold = last ? last.sold : 0;
  let held = last ? last.held : 0;
  if (s.inventory.status === "ok") {
    sold = s.inventory.data.reduce((n, x) => n + x.sold, 0);
    held = s.inventory.data.reduce((n, x) => n + x.held, 0);
  }
  const acc = acceptedOf(s);
  const sample = { t, sold, held, acc, rate: null };
  if (acc !== null && list.length) {
    let from = list[0];
    for (let i = list.length - 1; i >= 0; i--) {
      if (list[i].t <= t - WINDOW_SECONDS) {
        from = list[i];
        break;
      }
    }
    if (from.acc !== null && t - from.t >= 1) sample.rate = Math.max(0, (acc - from.acc) / (t - from.t));
  }
  if (last && t <= last.t) list[list.length - 1] = { ...sample, rate: sample.rate !== null ? sample.rate : last.rate };
  else list.push(sample);
  if (list.length > MAX_SAMPLES) history.samples = list.filter((x, i) => i % 2 === 0 || i === list.length - 1);
  if (history.soldOutAt === null && s.rush.tickets > 0 && sold >= s.rush.tickets) history.soldOutAt = t;
}

function renderHeadline(s) {
  const idle = s.rush.state === "idle";
  const running = s.rush.state === "running";
  const list = history.samples;
  const last = list.length ? list[list.length - 1] : null;
  const total = s.rush.tickets;
  const sold = last ? last.sold : 0;
  const held = last ? last.held : 0;
  const elapsed = idle ? 0 : ((s.rush.endedAt || s.at) - s.rush.startedAt) / 1000;
  $("h-elapsed").textContent = mmss(elapsed);
  $("h-state").textContent = idle ? "No rush yet" : running ? "Running" : s.rush.state === "stopped" ? "Stopped" : "Finished";
  setNum($("h-sold"), fmt(sold));
  $("h-share").textContent = idle ? "No rush yet" : "of " + fmt(total) + ", " + percent(sold, total) + "%";
  $("h-bar").style.width = percent(sold, total) + "%";
  setNum($("h-held"), fmt(held));
  const rate = last && last.rate !== null ? last.rate : null;
  setNum($("h-rate"), rate === null ? "none" : rate >= 10 ? fmt(rate) : String(Math.round(rate * 10) / 10));
  $("h-rate-sub").textContent = rate === null ? (idle ? "No rush yet" : "no count from the gateway yet")
    : running ? "over the last " + WINDOW_SECONDS + " s" : "over the last " + WINDOW_SECONDS + " s of the rush";
  if (history.soldOutAt !== null) {
    setNum($("h-sellout"), mmss(history.soldOutAt));
    $("h-sellout-sub").textContent = "all " + fmt(total) + " tickets sold";
  } else {
    setNum($("h-sellout"), idle || !running ? "none" : "not yet");
    $("h-sellout-sub").textContent = idle ? "No rush yet" : fmt(Math.max(0, total - sold)) + (running ? " tickets left" : " tickets were left");
  }
}

function renderTimeline(s) {
  const model = { samples: history.samples, total: s.rush.tickets, soldOutAt: history.soldOutAt };
  $("timeline-state").hidden = model.samples.length > 0;
  if (timeline) {
    timeline.update(model);
    return;
  }
  if (timelineLoading) return;
  timelineLoading = true;
  import("./timeline.js").then((module) => {
    timeline = module.mount($("timeline-chart"));
    if (lastSnapshot) renderTimeline(lastSnapshot);
  }).catch(() => {
    $("timeline-state").hidden = false;
    $("timeline-state").textContent = "The chart could not load. The numbers above and the tables below are the same data.";
  });
}

function render(s) {
  lastSnapshot = s;
  track(s);
  renderControls(s);
  renderHeadline(s);
  renderTimeline(s);
  announceEnd(s);
  renderStands(s);
  if (stadium) stadium.update(ticketsView(s));
  if (buy) buy.update(s);
  renderBuyers(s);
  renderPromises(s);
  renderRoom(s);
  renderGateway(s);
  renderServices(s);
  renderEvents(s);
}

/* Stream */

function connect() {
  const source = new EventSource("/api/stream");
  source.onmessage = (event) => {
    $("connection").hidden = true;
    render(JSON.parse(event.data));
  };
  source.onerror = () => {
    $("connection").hidden = false;
  };
}

// ?fixture feeds canned snapshots for developing the page without the stack; see fixture.js. The store and the admin page have their own, fixture-store.js.
if (new URLSearchParams(location.search).has("fixture")) {
  document.querySelector(".notice").textContent = "Simulated data. No backend is running behind this page, so every number and every order on it is made up by the page itself.";
  import("./fixture.js").then((fixture) => {
    rushApi = fixture.rushApi();
    fillForm(fixture.config);
    startBuy(fixture.buyApi(), true);
    fixture.start(render);
  });
} else {
  loadConfig().catch(() => message("Could not read the demo's settings.", "error"));
  startBuy(null, false);
  connect();
}

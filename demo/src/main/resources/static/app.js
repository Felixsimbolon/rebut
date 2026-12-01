"use strict";

const $ = (id) => document.getElementById(id);

const PHASES = [
  ["scheduled", "Not arrived yet"],
  ["queued", "In the waiting room"],
  ["ordering", "Ordering"],
  ["paying", "Paying"],
  ["done", "Done"],
  ["left", "Gave up or stopped"],
];
const KINDS = { rush: "Rush", room: "Room", service: "Service", "sold-out": "Sold out", promise: "Promise", error: "Error" };
const ORDER_STATUS_ORDER = ["PENDING", "HELD", "PAYING", "PAYMENT_CHECKING", "CONFIRMING", "CONFIRMED", "PAYMENT_FAILED",
  "REFUND_PENDING", "REFUNDED", "EXPIRED", "SOLD_OUT", "FAILED"];

let lastSnapshot = null;
let formFilled = false;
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

function message(value, isError) {
  const node = $("form-message");
  node.textContent = value;
  node.className = isError ? "message error" : "message";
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
  message("Starting.", false);
  const startHadFocus = document.activeElement === $("start");
  $("start").disabled = true;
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
    message("Rush started.", false);
    started = true;
  } catch (error) {
    message(error.message, true);
  }
  if (lastSnapshot) renderControls(lastSnapshot);
  // The disabled button drops focus to <body>. After a real start the heading takes it, so the next Tab reaches Stop rush.
  const stillLost = document.activeElement === document.body || document.activeElement === $("start");
  if (startHadFocus && stillLost) (started || $("start").disabled ? $("controls-h") : $("start")).focus();
});

$("stop").addEventListener("click", async () => {
  try {
    const result = await rushApi.stop();
    message(result.stopped ? "Rush stopped." : "No rush is running.", false);
  } catch (error) {
    message(error.message, true);
  }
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
    $(tab.getAttribute("aria-controls")).hidden = !on;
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
  $("start").disabled = running;
  $("stop").disabled = !running;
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

function renderStands(s) {
  const state = $("tiles-state");
  const holder = $("stands");
  if (s.inventory.status === "none") {
    state.hidden = false;
    state.textContent = s.rush.state === "idle" ? "No rush yet. Start one to see its tickets." : "Reading the tickets from Inventory.";
    clear(holder);
    standNodes.clear();
    return;
  }
  if (s.inventory.status === "unavailable") {
    state.hidden = false;
    state.textContent = "Inventory is not answering (" + s.inventory.reason + "). The tiles show the last counts until it does.";
    return;
  }
  state.hidden = true;
  const stands = s.inventory.data;
  const key = stands.map((x) => x.id).join(",");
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
      const grid = document.createElement("div");
      grid.className = "stand-tiles";
      const tiles = [];
      for (let i = 0; i < stand.total; i++) {
        const tile = document.createElement("span");
        tile.className = "tile available";
        grid.appendChild(tile);
        tiles.push(tile);
      }
      section.append(heading, grid);
      holder.appendChild(section);
      standNodes.set(stand.id, { counts, tiles });
    }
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
    node.counts.textContent = stand.sold + " sold, " + stand.held + " held, " + stand.available + " available of " + stand.total
      + (ofYours.length ? ". Yours: " + ofYours.join(", ") + "." : "");
    node.tiles.forEach((tile, i) => {
      const wanted = i < sold ? (i >= sold - yoursSold ? "yours-sold" : "sold")
        : i < sold + held ? (i >= sold + held - yoursHeld ? "yours-held" : "held") : "available";
      const label = "tile " + wanted;
      if (tile.dataset.state !== wanted) {
        tile.dataset.state = wanted;
        tile.className = label;
      }
    });
  }
}

function rows(body, pairs, emptyText) {
  clear(body);
  if (pairs.length === 0) {
    const tr = document.createElement("tr");
    const td = text(tr, "td", emptyText, "muted");
    td.colSpan = 2;
    body.appendChild(tr);
    return;
  }
  for (const [label, value] of pairs) {
    const tr = document.createElement("tr");
    text(tr, "td", label);
    text(tr, "td", String(value), "n");
    body.appendChild(tr);
  }
}

function renderBuyers(s) {
  const phases = s.buyers.phases;
  rows($("phase-rows"), PHASES.filter(([key]) => key in phases).map(([key, label]) => [label, phases[key]]), "No rush yet.");
  const by = s.orders.byStatus;
  const known = ORDER_STATUS_ORDER.filter((k) => k in by);
  const others = Object.keys(by).filter((k) => !ORDER_STATUS_ORDER.includes(k));
  const pairs = known.concat(others).map((k) => [k, by[k]]);
  if (s.orders.soldOutInQueue > 0) pairs.push(["Told sold out in the queue", s.orders.soldOutInQueue]);
  rows($("order-rows"), pairs, "No orders yet.");
  const visitor = s.orders.visitor;
  const apart = visitor && visitor.tracked > 0
    ? " Orders from Buy it yourself are counted apart: " + visitor.tracked + (visitor.tracked === 1 ? " order, " : " orders, ")
      + visitor.confirmedTickets + (visitor.confirmedTickets === 1 ? " ticket" : " tickets") + " confirmed to you."
    : "";
  $("orders-note").textContent = s.rush.state === "idle" ? "" : s.orders.confirmedTickets + " of " + s.rush.tickets
    + " tickets confirmed to the simulated buyers and bots." + apart;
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
  clear(numbers);
  const data = [["Letting in per second", room.data.rate], ["Waiting in line", room.data.queued],
    ["Let in, token still valid", room.data.admitted], ["Sold out", room.data.soldOut ? "yes" : "no"]];
  for (const [label, value] of data) {
    text(numbers, "dt", label);
    text(numbers, "dd", String(value));
  }
}

function renderGateway(s) {
  const body = $("gateway-rows");
  clear(body);
  const g = s.gateway;
  const note = $("gateway-metrics");
  if (!g.buyerOrders) {
    const tr = document.createElement("tr");
    const td = text(tr, "td", "No rush yet.", "muted");
    td.colSpan = 5;
    body.appendChild(tr);
    note.textContent = "";
    return;
  }
  const senders = [["Buyers", g.buyerOrders], ["Bots", g.botOrders]];
  const you = g.visitorOrders;
  if (you && you.accepted + you.limited + you.forbidden + you.unavailable + you.other > 0) senders.push(["You", you]);
  for (const [label, v] of senders) {
    const tr = document.createElement("tr");
    text(tr, "th", label).scope = "row";
    for (const value of [v.accepted, v.limited, v.forbidden, v.unavailable + v.other]) text(tr, "td", String(value), "n");
    body.appendChild(tr);
  }
  if (g.metrics.status === "ok") {
    const m = g.metrics.data;
    note.textContent = "Gateway's own counters " + (m.sinceRushStart ? "since the rush began" : "since the gateway started") + ": "
      + m.rateLimited + " limited, " + m.tokenRefused + " refused for a missing or bad token, " + m.joined + " joined the room, "
      + m.admitted + " let in.";
  } else {
    note.textContent = "The gateway's own counters are not answering (" + g.metrics.reason + ").";
  }
}

async function serviceAction(name, action, button) {
  button.disabled = true;
  try {
    await post("/api/services/" + name + "/" + action);
  } catch (error) {
    message(name + ": " + error.message, true);
  }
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
    node.info.hidden = bits.length === 0;
  }
}

let eventsKey = "";

function renderEvents(s) {
  const list = $("event-list");
  const key = JSON.stringify(s.events);
  if (key === eventsKey) return;
  eventsKey = key;
  clear(list);
  $("events-state").hidden = s.events.length > 0;
  for (const event of s.events) {
    const item = document.createElement("li");
    text(item, "span", time(event.at));
    const failed = event.kind === "promise" && event.text.includes("FAIL");
    text(item, "span", KINDS[event.kind] || event.kind, "kind " + (event.kind === "error" ? "error" : failed ? "promise-fail" : ""));
    text(item, "span", event.text);
    list.appendChild(item);
  }
}

function render(s) {
  lastSnapshot = s;
  renderControls(s);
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
  loadConfig().catch(() => message("Could not read the demo's settings.", true));
  startBuy(null, false);
  connect();
}

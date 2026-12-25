// Manage events: events, their categories with live counts, and the waiting room. It talks only to the demo service,
// or with ?fixture to fixture-store.js. A refusal from Inventory (409) is shown with the words it sent.
import { onSession, session, withSearch } from "./account.js";
import { $, apis, dateParts, el, focusLost, fromLocalInput, localInput, opening, plural, problem, showSimulatedNotice } from "./common.js";
import { poster } from "./poster.js";

const REFRESH_MS = 3000;

let api = null;
let limits = { admitRate: 100 };
let defaultRate = 20;
let events = [];
let detail = null;
let cards = new Map();
// Set while the room form holds something not saved yet, so the refresh does not overwrite it.
let roomEdited = false;

function say(text) {
  $("live").textContent = text;
}

function setMessage(id, text, isError) {
  const node = $(id);
  node.textContent = text;
  node.className = isError ? "message error" : "message";
}

const limited = (res) => res.status === 429
  ? "The gateway is limiting this browser tab (429). Try again in " + plural(res.retryAfter || 2, "second") + "."
  : problem(res);

const text = (id) => $(id).value.trim();
const whole = (value) => Number.isInteger(value) && value >= 1;

/* Events */

async function loadEvents() {
  const res = await api.events();
  const state = $("events-state");
  if (res.status === 200 && Array.isArray(res.body)) {
    events = res.body;
    renderEvents();
    state.textContent = events.length === 0 ? "There are no events yet. Create the first one above." : "";
  } else {
    state.textContent = "Could not load the events (" + problem(res) + "). Try Refresh.";
  }
}

function renderEvents() {
  const list = $("event-list");
  list.replaceChildren();
  for (const event of events) {
    const li = el("li", "erow");
    const link = el("a");
    link.href = "#event/" + event.id;
    const box = el("div", "poster-box");
    box.append(poster(event.name));
    const text = el("div");
    const parts = dateParts(event.startsAt);
    const sub = [event.city, parts ? parts.day + " " + parts.month : null].filter(Boolean).join(", ");
    text.append(el("strong", "", event.name), el("span", "sub", sub || "No city or date yet"));
    link.append(box, text);
    if (detail && detail.id === event.id) link.setAttribute("aria-current", "true");
    li.append(link);
    list.append(li);
  }
}

$("create-event").addEventListener("submit", async (event) => {
  event.preventDefault();
  const name = text("new-event");
  if (!name) return setMessage("create-message", "Give the event a name.", true);
  const starts = fromLocalInput($("new-starts").value);
  if ($("new-starts").value && !starts) return setMessage("create-message", "That date and time is not valid.", true);
  setMessage("create-message", "Creating the event.", false);
  const res = await api.createEvent({ name, venue: text("new-venue") || null, city: text("new-city") || null, startsAt: starts, description: text("new-desc") || null });
  if (res.status === 201 && res.body) {
    for (const id of ["new-event", "new-venue", "new-city", "new-starts", "new-desc"]) $(id).value = "";
    setMessage("create-message", "Created " + res.body.name + ". Add its categories below.", false);
    await loadEvents();
    location.hash = "#event/" + res.body.id;
  } else {
    setMessage("create-message", limited(res), true);
  }
});

$("events-refresh").addEventListener("click", loadEvents);

/* One event */

function routeId() {
  const [name, id] = location.hash.slice(1).split("/");
  return name === "event" && id ? id : null;
}

async function onRoute() {
  const id = routeId();
  if (!id) {
    detail = null;
    $("detail").hidden = true;
    renderEvents();
    return;
  }
  if (events.length === 0 || !events.some((e) => e.id === id)) await loadEvents();
  const found = events.find((e) => e.id === id);
  if (!found) {
    detail = null;
    $("detail").hidden = true;
    $("events-state").textContent = "That event does not exist any more.";
    return;
  }
  const changed = !detail || detail.id !== id;
  detail = { id, name: found.name, categories: [], room: null };
  $("detail").hidden = false;
  $("detail-h").textContent = found.name;
  fillDetails(found);
  if (changed) {
    for (const message of ["rename-message", "delete-message", "room-message", "add-message"]) setMessage(message, "", false);
    $("delete-confirm").hidden = true;
    $("delete-event").hidden = false;
    $("room-form").reset();
    roomEdited = false;
    showRoomLimits();
  }
  renderEvents();
  // Before the load, so the focus lands in the same place whether the answers are fast or slow.
  if (changed) $("detail-h").focus();
  await loadDetail();
}

function fillDetails(event) {
  $("rename-input").value = event.name;
  $("ed-venue").value = event.venue || "";
  $("ed-city").value = event.city || "";
  $("ed-starts").value = localInput(event.startsAt);
  $("ed-desc").value = event.description || "";
}

async function loadDetail() {
  const id = detail.id;
  const [list, summary, room] = await Promise.all([api.categories(id), api.summary(id), api.room(id)]);
  if (!detail || detail.id !== id) return;
  const state = $("detail-state");
  if (list.status === 404) {
    state.textContent = "That event does not exist any more.";
    await loadEvents();
    return;
  }
  if (list.status !== 200 || !Array.isArray(list.body)) {
    state.textContent = "Could not load the categories (" + problem(list) + ").";
    return;
  }
  const counts = new Map();
  if (summary.status === 200 && Array.isArray(summary.body)) {
    for (const row of summary.body) counts.set(row.id, row);
    state.textContent = "";
  } else {
    state.textContent = "The counts did not load (" + problem(summary) + "). The names and prices below are current.";
  }
  detail.categories = list.body.map((c) => {
    const row = counts.get(c.id);
    return row ? { ...c, total: row.total, available: row.available, held: row.held, sold: row.sold }
      : { ...c, held: null, sold: null };
  });
  buildCategories();
  showRoom(room);
}

/* Categories */

function countOf(value) {
  return value === null || value === undefined ? "unknown" : String(value);
}

function paintCounts(card, category) {
  card.available.textContent = countOf(category.available);
  card.held.textContent = countOf(category.held);
  card.sold.textContent = countOf(category.sold);
  // The bar shows sold, then held (hatched), then what is left as empty space; the numbers say the same in words.
  const total = category.total > 0 ? category.total : 0;
  const share = (n) => (typeof n === "number" && total ? Math.min(100, Math.max(0, (n / total) * 100)) : 0);
  card.soldBar.style.width = share(category.sold) + "%";
  card.heldBar.style.width = share(category.held) + "%";
}

function buildCategories() {
  const box = $("categories");
  box.replaceChildren();
  cards = new Map();
  $("categories-state").textContent = detail.categories.length === 0
    ? "This event has no categories yet. Add one below." : "";
  for (const category of detail.categories) {
    const form = el("form", "cat-card");
    const fields = el("div", "fields three");
    const field = (label, type, value, min) => {
      const wrap = el("div");
      const input = el("input");
      input.id = "cat-" + category.id + "-" + label.split(",")[0].toLowerCase().replace(/\s+/g, "-");
      const caption = el("label", "", label);
      caption.htmlFor = input.id;
      input.type = type;
      if (type === "number") {
        input.min = String(min);
        input.inputMode = "numeric";
      } else {
        input.maxLength = 200;
        input.autocomplete = "off";
      }
      input.required = true;
      input.value = String(value);
      wrap.append(caption, input);
      fields.append(wrap);
      return input;
    };
    const name = field("Name", "text", category.name);
    const price = field("Price, whole rupiah", "number", category.price, 1);
    const reserved = category.kind === "RESERVED";
    const total = field(reserved ? "Numbered seats" : "Total tickets", "number", category.total, 1);
    // A reserved category's total is its number of seats, which Inventory does not let anyone change.
    total.readOnly = reserved;
    const counts = el("dl", "counts");
    const stat = (label, key) => {
      const wrap = el("div");
      const value = el("dd");
      const term = el("dt");
      term.append(el("i", "key " + key), label);
      wrap.append(term, value);
      counts.append(wrap);
      return value;
    };
    const meter = el("div", "meter");
    meter.setAttribute("aria-hidden", "true");
    const soldBar = el("i", "m-sold");
    const heldBar = el("i", "m-held");
    meter.append(soldBar, heldBar);
    const card = { category, base: { name: category.name, price: category.price, total: category.total }, name, price, total, soldBar, heldBar,
      available: stat("Available", "free"), held: stat("Held", "held"), sold: stat("Sold", "sold") };
    paintCounts(card, category);
    const save = el("button", "btn", "Save changes");
    save.type = "submit";
    const remove = el("button", "btn danger", "Delete category");
    remove.type = "button";
    const row = el("div", "row");
    row.append(save, remove);
    const confirm = el("div", "confirm-row");
    confirm.hidden = true;
    confirm.append(el("p", "", "Delete " + category.name + "? This cannot be undone. Inventory refuses while it has tickets held or sold."));
    const confirmRow = el("div", "row");
    const yes = el("button", "btn danger", "Yes, delete it");
    yes.type = "button";
    const no = el("button", "btn quiet", "Keep it");
    no.type = "button";
    confirmRow.append(yes, no);
    confirm.append(confirmRow);
    const message = el("p", "message");
    message.setAttribute("role", "status");
    form.append(el("h4", "", category.name), counts, meter, fields, row, confirm, message);
    box.append(form);
    card.message = message;
    cards.set(category.id, card);

    form.addEventListener("submit", (event) => {
      event.preventDefault();
      saveCategory(card);
    });
    remove.addEventListener("click", () => {
      confirm.hidden = false;
      remove.hidden = true;
      yes.focus();
    });
    no.addEventListener("click", () => {
      confirm.hidden = true;
      remove.hidden = false;
      remove.focus();
    });
    yes.addEventListener("click", () => deleteCategory(card));
  }
}

async function saveCategory(card) {
  const change = {};
  const name = card.name.value.trim();
  const price = Number(card.price.value);
  const total = Number(card.total.value);
  if (!name) return setNote(card, "Give the category a name.", true);
  if (!whole(price) || !whole(total)) return setNote(card, "The price and the total are whole numbers of at least 1.", true);
  if (name !== card.base.name) change.name = name;
  if (price !== card.base.price) change.price = price;
  if (total !== card.base.total) change.total = total;
  if (Object.keys(change).length === 0) return setNote(card, "Nothing to change.", false);
  setNote(card, "Saving.", false);
  const res = await api.updateCategory(card.category.id, change);
  if (!detail || !cards.has(card.category.id)) return;
  if (res.status === 200 && res.body) {
    card.category = { ...card.category, ...res.body };
    card.base = { name: card.category.name, price: card.category.price, total: card.category.total };
    card.name.value = card.category.name;
    card.price.value = String(card.category.price);
    card.total.value = String(card.category.total);
    setNote(card, "Saved.", false);
    say("Saved " + card.category.name + ".");
    refreshCounts();
  } else if (res.status === 404) {
    setNote(card, "That category does not exist any more. Reloading the list.", true);
    loadDetail();
  } else {
    // Inventory kept the old total, so the field must not go on showing the refused one.
    if (res.status === 409) card.total.value = String(card.base.total);
    setNote(card, limited(res), true);
  }
}

async function deleteCategory(card) {
  setNote(card, "Deleting.", false);
  const res = await api.deleteCategory(card.category.id);
  if (!detail) return;
  if (res.status === 204 || res.status === 404) {
    say("Deleted " + card.category.name + ".");
    await loadDetail();
    if (focusLost()) $("categories-h").focus();
    return;
  }
  setNote(card, limited(res), true);
}

function setNote(card, message, isError) {
  card.message.textContent = message;
  card.message.className = isError ? "message error" : "message";
}

// The same limits as Inventory's, so a layout it would refuse is explained before it is sent.
const MAX_ROW = 100;
const MAX_SEATS = 2000;

function paintLayout() {
  const reserved = $("add-reserved").checked;
  $("add-layout").hidden = !reserved;
  $("add-total-field").hidden = reserved;
  $("add-total").required = !reserved;
  for (const id of ["add-rows", "add-per-row"]) $(id).required = reserved;
  const seats = Number($("add-rows").value) * Number($("add-per-row").value);
  $("add-layout-hint").textContent = whole(seats)
    ? plural(seats, "seat") + " in all. Row A is nearest the stage."
    : "Row A is nearest the stage.";
}

$("add-reserved").addEventListener("change", paintLayout);
$("add-rows").addEventListener("input", paintLayout);
$("add-per-row").addEventListener("input", paintLayout);
paintLayout();

$("add-category").addEventListener("submit", async (event) => {
  event.preventDefault();
  if (!detail) return;
  const name = text("add-name");
  const price = Number($("add-price").value);
  const total = Number($("add-total").value);
  if (!name) return setMessage("add-message", "Give the category a name.", true);
  let body;
  if ($("add-reserved").checked) {
    const rows = Number($("add-rows").value);
    const seatsPerRow = Number($("add-per-row").value);
    if (!whole(price)) return setMessage("add-message", "The price is a whole number of at least 1.", true);
    if (!whole(rows) || !whole(seatsPerRow) || rows > MAX_ROW || seatsPerRow > MAX_ROW || rows * seatsPerRow > MAX_SEATS) {
      return setMessage("add-message", "Rows and seats per row are 1 to " + MAX_ROW + ", with at most " + MAX_SEATS + " seats in all.", true);
    }
    body = { name, price, layout: { rows, seatsPerRow, section: text("add-section") } };
  } else {
    if (!whole(price) || !whole(total)) return setMessage("add-message", "The price and the total are whole numbers of at least 1.", true);
    body = { name, total, price };
  }
  setMessage("add-message", "Adding the category.", false);
  const res = await api.createCategory(detail.id, body);
  if (res.status === 201) {
    for (const id of ["add-name", "add-price", "add-total", "add-rows", "add-per-row", "add-section"]) $(id).value = "";
    paintLayout();
    setMessage("add-message", "Added " + name + ".", false);
    say("Added " + name + ".");
    await loadDetail();
    $("add-name").focus();
  } else {
    setMessage("add-message", limited(res), true);
  }
});

/* Event name and delete */

$("rename-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  if (!detail) return;
  const name = text("rename-input");
  if (!name) return setMessage("rename-message", "Give the event a name.", true);
  const starts = fromLocalInput($("ed-starts").value);
  if ($("ed-starts").value && !starts) return setMessage("rename-message", "That date and time is not valid.", true);
  setMessage("rename-message", "Saving.", false);
  // A null clears the field in the service; the form sends all of them so what is on screen is what is stored.
  const res = await api.updateEvent(detail.id, { name, venue: text("ed-venue") || null, city: text("ed-city") || null, startsAt: starts, description: text("ed-desc") || null });
  if (res.status === 200) {
    detail.name = name;
    const known = events.find((e) => e.id === detail.id);
    if (known) Object.assign(known, res.body || { name });
    $("detail-h").textContent = name;
    renderEvents();
    setMessage("rename-message", "Saved.", false);
    say("Event details saved.");
  } else {
    setMessage("rename-message", limited(res), true);
  }
});

$("delete-event").addEventListener("click", () => {
  $("delete-confirm").hidden = false;
  $("delete-event").hidden = true;
  $("delete-yes").focus();
});

$("delete-no").addEventListener("click", () => {
  $("delete-confirm").hidden = true;
  $("delete-event").hidden = false;
  $("delete-event").focus();
});

$("delete-yes").addEventListener("click", async () => {
  if (!detail) return;
  setMessage("delete-message", "Deleting the event.", false);
  const res = await api.deleteEvent(detail.id);
  $("delete-confirm").hidden = true;
  $("delete-event").hidden = false;
  if (res.status === 204 || res.status === 404) {
    say("Event deleted.");
    detail = null;
    $("detail").hidden = true;
    location.hash = "";
    await loadEvents();
    $("events-h").focus();
  } else {
    setMessage("delete-message", limited(res), true);
    $("delete-event").focus();
  }
});

/* Waiting room */

function showRoomLimits() {
  const adaptive = $("room-adaptive").checked;
  $("room-limits").hidden = !adaptive;
  // Disabled while hidden, so a value left in them cannot block the form.
  for (const id of ["room-min", "room-max", "room-target"]) $(id).disabled = !adaptive;
  $("room-rate-label").textContent = adaptive ? "Starting rate per second" : "Admit rate per second";
}

/** The p95 is the upper edge of the slowest bucket needed, and past the last bucket it has no edge. */
function p95Text(ms) {
  return ms > 60000 ? "over 60000 ms" : "up to " + ms + " ms";
}

function describeAdaptive(room) {
  let line = "The rate moves between " + room.minRate + " and " + room.maxRate + " per second to keep p95 under " + room.targetP95Ms + " ms.";
  if (typeof room.lastP95Ms === "number") {
    line += " Last measured: p95 " + p95Text(room.lastP95Ms) + ", " + Math.round(room.lastErrorShare * 1000) / 10 + "% failed.";
  }
  const changed = dateParts(room.lastAdjustedAt);
  if (changed) line += " Last change: " + (room.lastDirection === "UP" ? "up" : "down") + " at " + changed.time + ".";
  return line;
}

function describeRoom(room) {
  const bits = ["The waiting room is on, admitting " + room.rate + " per second."];
  if (room.mode === "ADAPTIVE") bits.push(describeAdaptive(room));
  if (room.opensAt && !room.drawn) {
    bits.push("The sale opens at " + opening(room.opensAt) + ". " + plural(room.lobby, "buyer") + " in the lobby.");
  }
  if (room.drawn) bits.push("The lottery drew " + plural(room.lobbySize, "buyer") + " from the lobby into the line.");
  if (typeof room.queued === "number") bits.push(plural(room.queued, "buyer") + " in line.");
  if (typeof room.admitted === "number") bits.push(room.admitted + " admitted so far.");
  if (room.soldOut) bits.push("The room reports the event sold out.");
  return bits.join(" ");
}

function fillRoomForm(room) {
  const rate = $("room-rate");
  if (!room.open) {
    if (!rate.value) rate.value = String(defaultRate);
    return;
  }
  rate.value = String(room.rate);
  $("room-adaptive").checked = room.mode === "ADAPTIVE";
  if (room.mode === "ADAPTIVE") {
    $("room-min").value = String(room.minRate);
    $("room-max").value = String(room.maxRate);
    $("room-target").value = String(room.targetP95Ms);
  }
  showRoomLimits();
}

function showRoom(res) {
  const state = $("room-state");
  if (res.status !== 200 || !res.body) {
    state.textContent = "Could not read the waiting room (" + problem(res) + ").";
    return;
  }
  const room = res.body;
  const offHadFocus = document.activeElement === $("room-off");
  $("room-off").hidden = !room.open;
  if (offHadFocus && focusLost()) $("room-h").focus();
  $("room-on").textContent = room.open ? "Save settings" : "Turn on";
  state.textContent = room.open ? describeRoom(room) : "The waiting room is off. Buyers go straight to ordering.";
  if (!roomEdited) fillRoomForm(room);
}

$("room-form").addEventListener("input", () => {
  roomEdited = true;
  showRoomLimits();
});

$("room-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  if (!detail) return;
  const rate = Number($("room-rate").value);
  if (!whole(rate) || rate > limits.admitRate) {
    return setMessage("room-message", "The admit rate is a whole number from 1 to " + limits.admitRate + " per second.", true);
  }
  const body = { open: true, rate };
  const opensAt = fromLocalInput($("room-opens").value);
  if (opensAt) body.opensAt = opensAt;
  if ($("room-adaptive").checked) {
    const minRate = Number($("room-min").value);
    const maxRate = Number($("room-max").value);
    const targetP95Ms = Number($("room-target").value);
    if (!whole(minRate) || !whole(maxRate) || minRate > rate || maxRate < rate || maxRate > limits.admitRate) {
      return setMessage("room-message", "The starting rate has to be between the lowest and the highest, and the highest at most "
        + limits.admitRate + " per second.", true);
    }
    if (!whole(targetP95Ms)) {
      return setMessage("room-message", "The target p95 is a whole number of milliseconds, at least 1.", true);
    }
    Object.assign(body, { adaptive: true, minRate, maxRate, targetP95Ms });
  }
  setMessage("room-message", "Saving.", false);
  const res = await api.setRoom(detail.id, body);
  if (res.status === 200) {
    roomEdited = false;
    // A time sent again would be a new draw, so the field does not keep it.
    $("room-opens").value = "";
    setMessage("room-message", "The waiting room is on at " + rate + " per second.", false);
    say("Waiting room on.");
    showRoom(res);
  } else {
    setMessage("room-message", limited(res), true);
  }
});

$("room-off").addEventListener("click", async () => {
  if (!detail) return;
  setMessage("room-message", "Turning the waiting room off.", false);
  const res = await api.setRoom(detail.id, { open: false });
  if (res.status === 200) {
    roomEdited = false;
    $("room-opens").value = "";
    setMessage("room-message", "The waiting room is off.", false);
    say("Waiting room off.");
    showRoom(res);
  } else {
    setMessage("room-message", limited(res), true);
  }
});

/* Live counts */

async function refreshCounts() {
  if (!detail || document.visibilityState !== "visible") return;
  const id = detail.id;
  const [summary, room] = await Promise.all([api.summary(id), api.room(id)]);
  if (!detail || detail.id !== id) return;
  if (summary.status === 200 && Array.isArray(summary.body)) {
    const same = summary.body.length === cards.size && summary.body.every((row) => cards.has(row.id));
    if (!same) {
      loadDetail();
      return;
    }
    for (const row of summary.body) {
      const card = cards.get(row.id);
      card.category = { ...card.category, total: row.total, available: row.available, held: row.held, sold: row.sold };
      paintCounts(card, card.category);
    }
  }
  if (room.status === 200) showRoom(room);
}

/** Manage events is for admin accounts: everyone else sees why, and what to do, in place of the page. */
function paintGate(me) {
  const open = me.authenticated && me.role === "ADMIN";
  $("admin-gate").hidden = open;
  $("admin-grid").hidden = !open;
  document.querySelector(".admin-head").hidden = !open && me.authenticated;
  if (open) return;
  $("gate-title").textContent = me.authenticated ? "This account is not an admin" : "Log in as an admin to manage events";
  $("gate-text").textContent = me.authenticated
    ? "You are logged in as " + me.username + ". Only an admin account can create or change events. Log out, then log in with an admin account."
    : "Only an admin account can create or change events. Buying tickets and browsing need no admin account.";
  const next = encodeURIComponent(location.pathname + location.search + location.hash);
  $("gate-login").href = withSearch("login.html?next=" + next);
  $("gate-signup").href = withSearch("signup.html?next=" + next);
  $("gate-login").parentElement.hidden = me.authenticated;
}

async function start() {
  showSimulatedNotice();
  const me = await session();
  paintGate(me);
  onSession(paintGate);
  // Logging in happens on its own page, which sends the person back here, so a gate that is showing stays until then.
  if (!(me.authenticated && me.role === "ADMIN")) return;
  const loaded = await apis();
  api = loaded.admin;
  const config = loaded.config || {};
  if (config.limits && config.limits.admitRate) limits = config.limits;
  if (config.defaults && config.defaults.admitRate) defaultRate = config.defaults.admitRate;
  for (const id of ["room-rate", "room-min", "room-max"]) $(id).max = String(limits.admitRate);
  // As the default value, so a form reset for the next event keeps it.
  $("room-max").defaultValue = String(limits.admitRate);
  window.addEventListener("hashchange", onRoute);
  setInterval(refreshCounts, REFRESH_MS);
  await loadEvents();
  await onRoute();
}

start();

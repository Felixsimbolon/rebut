// Manage events: events, their categories with live counts, and the waiting room. It talks only to the demo service,
// or with ?fixture to fixture-store.js. A refusal from Inventory (409) is shown with the words it sent.
import { $, apis, el, focusLost, plural, problem, showSimulatedNotice } from "./common.js";

const REFRESH_MS = 3000;

let api = null;
let limits = { admitRate: 100 };
let defaultRate = 20;
let events = [];
let detail = null;
let cards = new Map();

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
    const li = el("li", "card");
    const link = el("a");
    link.href = "#event/" + event.id;
    link.append(el("strong", "", event.name));
    if (detail && detail.id === event.id) link.setAttribute("aria-current", "true");
    li.append(link);
    list.append(li);
  }
}

$("create-event").addEventListener("submit", async (event) => {
  event.preventDefault();
  const name = text("new-event");
  if (!name) return setMessage("create-message", "Give the event a name.", true);
  setMessage("create-message", "Creating the event.", false);
  const res = await api.createEvent(name);
  if (res.status === 201 && res.body) {
    $("new-event").value = "";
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
  $("rename-input").value = found.name;
  if (changed) {
    for (const message of ["rename-message", "delete-message", "room-message", "add-message"]) setMessage(message, "", false);
    $("delete-confirm").hidden = true;
    $("delete-event").hidden = false;
  }
  renderEvents();
  // Before the load, so the focus lands in the same place whether the answers are fast or slow.
  if (changed) $("detail-h").focus();
  await loadDetail();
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
}

function buildCategories() {
  const box = $("categories");
  box.replaceChildren();
  cards = new Map();
  $("categories-state").textContent = detail.categories.length === 0
    ? "This event has no categories yet. Add one below." : "";
  for (const category of detail.categories) {
    const form = el("form", "category");
    const fields = el("div", "category-fields");
    const field = (label, type, value, min) => {
      const wrap = el("label", "", label);
      const input = el("input");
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
      wrap.append(input);
      fields.append(wrap);
      return input;
    };
    const name = field("Name", "text", category.name);
    const price = field("Price, whole rupiah", "number", category.price, 1);
    const total = field("Total tickets", "number", category.total, 1);
    const counts = el("dl", "counts");
    const stat = (label) => {
      const wrap = el("div");
      const value = el("dd");
      wrap.append(el("dt", "", label), value);
      counts.append(wrap);
      return value;
    };
    const card = { category, base: { name: category.name, price: category.price, total: category.total }, name, price, total, available: stat("Available"), held: stat("Held"), sold: stat("Sold") };
    paintCounts(card, category);
    const save = el("button", "primary", "Save changes");
    save.type = "submit";
    const remove = el("button", "danger", "Delete category");
    remove.type = "button";
    const row = el("div", "row");
    row.append(save, remove);
    const confirm = el("div", "confirm-row");
    confirm.hidden = true;
    confirm.append(el("p", "", "Delete " + category.name + "? This cannot be undone. Inventory refuses while it has tickets held or sold."));
    const confirmRow = el("div", "row");
    const yes = el("button", "danger", "Yes, delete it");
    yes.type = "button";
    const no = el("button", "", "Keep it");
    no.type = "button";
    confirmRow.append(yes, no);
    confirm.append(confirmRow);
    const message = el("p", "message");
    message.setAttribute("role", "status");
    form.append(el("h4", "sr-only", category.name), fields, counts, row, confirm, message);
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

$("add-category").addEventListener("submit", async (event) => {
  event.preventDefault();
  if (!detail) return;
  const name = text("add-name");
  const price = Number($("add-price").value);
  const total = Number($("add-total").value);
  if (!name) return setMessage("add-message", "Give the category a name.", true);
  if (!whole(price) || !whole(total)) return setMessage("add-message", "The price and the total are whole numbers of at least 1.", true);
  setMessage("add-message", "Adding the category.", false);
  const res = await api.createCategory(detail.id, { name, total, price });
  if (res.status === 201) {
    for (const id of ["add-name", "add-price", "add-total"]) $(id).value = "";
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
  setMessage("rename-message", "Saving.", false);
  const res = await api.renameEvent(detail.id, name);
  if (res.status === 200) {
    detail.name = name;
    const known = events.find((e) => e.id === detail.id);
    if (known) known.name = name;
    $("detail-h").textContent = name;
    renderEvents();
    setMessage("rename-message", "Saved.", false);
    say("Event renamed.");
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

function showRoom(res) {
  const state = $("room-state");
  const rate = $("room-rate");
  if (res.status !== 200 || !res.body) {
    state.textContent = "Could not read the waiting room (" + problem(res) + ").";
    return;
  }
  const room = res.body;
  const offHadFocus = document.activeElement === $("room-off");
  $("room-off").hidden = !room.open;
  if (offHadFocus && focusLost()) $("room-h").focus();
  $("room-on").textContent = room.open ? "Change rate" : "Turn on";
  if (room.open) {
    const bits = ["The waiting room is on, admitting " + room.rate + " per second."];
    if (typeof room.queued === "number") bits.push(plural(room.queued, "buyer") + " in line.");
    if (typeof room.admitted === "number") bits.push(room.admitted + " admitted so far.");
    if (room.soldOut) bits.push("The room reports the event sold out.");
    state.textContent = bits.join(" ");
    if (document.activeElement !== rate) rate.value = String(room.rate);
  } else {
    state.textContent = "The waiting room is off. Buyers go straight to ordering.";
    if (document.activeElement !== rate && !rate.value) rate.value = String(defaultRate);
  }
}

$("room-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  if (!detail) return;
  const rate = Number($("room-rate").value);
  if (!whole(rate) || rate > limits.admitRate) {
    return setMessage("room-message", "The admit rate is a whole number from 1 to " + limits.admitRate + " per second.", true);
  }
  setMessage("room-message", "Saving.", false);
  const res = await api.setRoom(detail.id, { open: true, rate });
  if (res.status === 200) {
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

async function start() {
  showSimulatedNotice();
  const loaded = await apis();
  api = loaded.admin;
  const config = loaded.config || {};
  if (config.limits && config.limits.admitRate) limits = config.limits;
  if (config.defaults && config.defaults.admitRate) defaultRate = config.defaults.admitRate;
  $("room-rate").max = String(limits.admitRate);
  window.addEventListener("hashchange", onRoute);
  setInterval(refreshCounts, REFRESH_MS);
  await loadEvents();
  await onRoute();
}

start();

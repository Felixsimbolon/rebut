// The store: events with posters, an event's ticket categories, checkout (waiting room, order, hold, payment) and My orders.
// It talks only to the demo service, or with ?fixture to fixture-store.js. The checkout flow follows the Buy it yourself
// panel in buy.js, which stays as it is for the load test page.
import { onSession, refresh as recheckSession, session, withSearch } from "./account.js";
import { $, apis, clock, dateParts, el, focusLost, groupCode, instant, newKey, opening, plural, problem, rupiah, showSimulatedNotice, simulated } from "./common.js";
import { CARDS } from "./cards.js";
import { demoBars, poster } from "./poster.js";
import { forgetTickets, setUpTickets, showOffers, showResale, showTickets, stopResale } from "./tickets.js";

const FINAL = new Set(["CONFIRMED", "PAYMENT_FAILED", "REFUNDED", "SOLD_OUT", "FAILED", "CANCELLED"]);

const EXPLAIN = {
  PENDING: "The order was accepted and Inventory is checking whether the tickets can be held.",
  HELD: "The tickets are held for you and nobody else can buy them until the timer ends. Pay with the payment code or a test card before then, or cancel the order.",
  PAYING: "Payment is calling the fake bank.",
  PAYMENT_CHECKING: "The bank did not answer. Payment keeps asking it what happened, so this can take a while.",
  CONFIRMING: "The bank took the money and Inventory is asked to confirm the tickets.",
  CONFIRMED: "Paid. The tickets are yours.",
  PAYMENT_FAILED: "The payment did not go through, so no money moved. The tickets were released and went back on sale.",
  EXPIRED: "The hold ran out before a payment finished, so the tickets went back on sale. If a payment still succeeds after that, the money is refunded.",
  REFUND_PENDING: "The bank took the money but the tickets could not be given. A refund is on its way.",
  REFUNDED: "The bank took the money but the tickets could not be given, so the money was refunded.",
  SOLD_OUT: "The last tickets of this category went before your order. No order was kept and no money moved.",
  FAILED: "Inventory refused the order, for example because the category is not in this event any more. No money moved.",
  CANCELLED: "The order was cancelled before it was paid. The tickets went back on sale and no money moved.",
};

// Why Inventory refused seats, shown in place of the general text for a FAILED order.
const SEAT_REFUSALS = {
  SEATS_TAKEN: "Someone else got one of those seats first. Nothing was held and no money moved.",
  NO_ADJACENT_SEATS: "Enough seats are free, but not that many side by side in one row. Ask for fewer, or pick seats on the map. No money moved.",
  INVALID_SEATS: "Those seats are not part of this category. No money moved.",
};
const explainFor = (status, reason) => (status === "FAILED" && SEAT_REFUSALS[reason]) || EXPLAIN[status] || "The order is " + status + ".";

// The same loose shape and length limit as the demo service and Order, so a typo is caught before the wait in the queue.
const EMAIL_SHAPE = /^[^@\s]+@[^@\s]+\.[^@\s]+$/;
const EMAIL_MAX = 254;
const NAMES_KEY = "rebut-store-names-2";
// An order list names its categories by id only, so names are looked up in at most this many of the newest events.
const NAME_LOOKUP_EVENTS = 10;
// Cards show a lowest price, which needs one category call per event; the rest say where to look.
const PRICE_LOOKUPS = 24;
const PRICE_WORKERS = 4;
const REFRESH_MS = 3000;
// With a stream open the place or the order is still read this often, in case the connection died without saying so.
const LIVE_CHECK_MS = 30000;

let api = null;
let max = 4;
let followMs = null;
let events = [];
let current = null;
let flow = null;
let rows = [];
let rowsKey = "";
const rowMessages = new Map();
const triedNames = new Set();
let resolving = false;
let route = { name: "events", id: null };
const catalog = new Map();
const cards = new Map();
const filter = { query: "", city: "" };
let priceRun = 0;
// The seat map of the chosen reserved category, and the seats picked on it (id to label, in map order).
const seatMap = { categoryId: null, seats: [], picked: new Map() };

/* Names of categories, kept so an order list can say "Floor" and not an id */

const names = new Map();
try {
  for (const [id, value] of JSON.parse(sessionStorage.getItem(NAMES_KEY) || "[]")) names.set(id, value);
} catch (e) {
  // Blocked or broken storage: names are looked up again.
}

function remember(category, event) {
  names.set(category.id, { category: category.name, event: event.name, eventId: event.id });
  try {
    sessionStorage.setItem(NAMES_KEY, JSON.stringify([...names]));
  } catch (e) {
    // Names then last until the page reloads.
  }
}

function labelOf(categoryId) {
  return names.get(categoryId) || { category: "Category " + categoryId.slice(0, 8), event: null, eventId: null };
}

const eventById = (id) => (id ? events.find((e) => e.id === id) || null : null);

/* Small helpers */

function say(text) {
  $("live").textContent = text;
}

function chipClass(status) {
  if (status === "CONFIRMED") return "chip ok";
  if (status === "PAYMENT_FAILED" || status === "FAILED") return "chip bad";
  return FINAL.has(status) || status === "EXPIRED" ? "chip" : "chip wait";
}

function svg(className, size, build) {
  const NS = "http://www.w3.org/2000/svg";
  const node = document.createElementNS(NS, "svg");
  node.setAttribute("viewBox", "0 0 20 20");
  node.setAttribute("width", String(size));
  node.setAttribute("height", String(size));
  node.setAttribute("aria-hidden", "true");
  node.setAttribute("focusable", "false");
  node.setAttribute("class", className);
  for (const [tag, attrs] of build) {
    const child = document.createElementNS(NS, tag);
    for (const [k, v] of Object.entries(attrs)) child.setAttribute(k, v);
    node.append(child);
  }
  return node;
}

// Calendar and pin say when and where; the card is a payment method; check and cross mark a finished checkout step.
const ICONS = {
  pin: () => svg("ico", 16, [["path", { d: "M10 18s6-5.2 6-10a6 6 0 1 0-12 0c0 4.8 6 10 6 10z" }], ["circle", { cx: 10, cy: 8, r: 2.2 }]]),
  calendar: () => svg("ico", 16, [["rect", { x: 3, y: 4, width: 14, height: 13, rx: 2 }], ["path", { d: "M3 8h14M7 2v4M13 2v4" }]]),
  card: () => svg("ico", 18, [["rect", { x: 2, y: 4, width: 16, height: 12, rx: 2 }], ["path", { d: "M2 8h16M5 13h4" }]]),
  check: () => svg("ico", 16, [["path", { d: "M4 10.5l4 4 8-9" }]]),
  cross: () => svg("ico", 14, [["path", { d: "M5 5l10 10M15 5L5 15" }]]),
};

function line(icon, text, className) {
  const p = el("p", className || "where");
  p.append(ICONS[icon](), el("span", "", text));
  return p;
}

const venueText = (event) => [event.venue, event.city].filter(Boolean).join(", ") || "Venue to be announced";

function whenText(event, long) {
  const parts = dateParts(event.startsAt);
  if (!parts) return "Date to be announced";
  return long ? parts.long + ", " + parts.time : parts.day + " " + parts.month + ", " + parts.time;
}

function dateBadge(event) {
  const parts = dateParts(event.startsAt);
  const badge = el("div", parts ? "date-badge" : "date-badge tba");
  if (parts) {
    badge.append(el("span", "day", parts.day), el("span", "mon", parts.month));
  } else {
    const short = el("span", "", "TBA");
    short.setAttribute("aria-hidden", "true");
    badge.append(short, el("span", "sr-only", "Date to be announced"));
  }
  return badge;
}

function pause(f, ms) {
  return new Promise((resolve) => {
    f.wake = resolve;
    f.timer = setTimeout(resolve, ms);
  });
}

// Counts a 429's Retry-After down in plain words and resolves when it is over or the flow is stopped.
function limitedWait(f, res, target) {
  return new Promise((resolve) => {
    let left = res.retryAfter === null ? 2 : Math.max(1, res.retryAfter);
    const text = () => "The gateway is limiting this browser tab (429). "
      + (res.retryAfter === null ? "Trying again in a moment." : "It asks for " + plural(left, "second") + " of waiting, then the page tries again.");
    target.textContent = text();
    say(text());
    f.wake = resolve;
    f.limit = setInterval(() => {
      left -= 1;
      if (left <= 0) {
        clearInterval(f.limit);
        target.textContent = "";
        resolve();
      } else {
        target.textContent = text();
      }
    }, 1000);
  });
}

function stopTimers(f) {
  closeStream(f);
  clearTimeout(f.timer);
  clearInterval(f.hold);
  clearInterval(f.limit);
  const wake = f.wake;
  f.wake = null;
  if (wake) wake();
}

/* Streams: the server says when something changed. While none is open (refused, cut, or simulated) the page polls. */

function listen(f, stream, name, heard) {
  closeStream(f);
  f.stream = stream;
  stream.addEventListener(name, (event) => {
    f.live = true;
    heard(JSON.parse(event.data));
  });
  // EventSource opens a cut stream again by itself; a refused one (503 at the gateway's limit) stays closed.
  stream.onerror = () => {
    f.live = false;
    hear(f);
  };
}

function closeStream(f) {
  if (f.stream) f.stream.close();
  f.stream = null;
  f.live = false;
}

// Ends the follower's rest only, never the wait a 429 asked for.
function hear(f) {
  f.news = true;
  if (f.resting) nudge(f);
}

// Between two looks: until the stream has news, or without a stream for the usual polling pause.
async function rest(f, ms) {
  if (f.news) return;
  f.resting = true;
  await pause(f, f.live ? LIVE_CHECK_MS : ms);
  f.resting = false;
}

const alive = (f) => flow === f;
const inProgress = () => flow !== null && flow.step !== "done";

/* Views */

const VIEWS = { events: "view-events", event: "view-event", checkout: "view-checkout", orders: "view-orders",
  tickets: "view-tickets", resale: "view-resale" };
const HEADINGS = { events: "events-h", event: "event-h", checkout: "checkout-h", orders: "orders-h", tickets: "tickets-h",
  resale: "resale-view-h" };

function parseRoute() {
  const [name, id] = location.hash.slice(1).split("/");
  if (name === "event" && id) return { name: "event", id };
  if (name === "resale" && id) return { name: "resale", id };
  // A claim link opens My tickets with its code filled in.
  if (name === "tickets" || name === "claim") return { name: "tickets", id: name === "claim" ? id || null : null };
  if (name === "orders" || name === "checkout") return { name, id: null };
  return { name: "events", id: null };
}

function go(hash) {
  if (location.hash === hash) onRoute(false);
  else location.hash = hash;
}

function markNav() {
  for (const link of document.querySelectorAll("[data-nav]")) {
    const page = route.name === "orders" ? "orders" : route.name === "tickets" || route.name === "resale" ? "tickets" : "buy";
    const here = link.dataset.nav === page;
    if (here) link.setAttribute("aria-current", "page");
    else link.removeAttribute("aria-current");
  }
}

function showResume() {
  const bar = $("resume");
  bar.hidden = !flow || route.name === "checkout";
  if (flow) {
    bar.firstElementChild.textContent = flow.step === "done" ? "Your last checkout has finished." : "You have a checkout in progress.";
    $("nav-checkout").textContent = flow.step === "done" ? "See the result" : "Continue checkout";
  }
}

function onRoute(moved) {
  route = parseRoute();
  for (const [name, id] of Object.entries(VIEWS)) $(id).hidden = name !== route.name;
  markNav();
  showResume();
  if (route.name !== "event") document.title = "Rebut tickets";
  paintGates();
  if (route.name !== "resale") stopResale();
  if (route.name === "events") loadEvents();
  else if (route.name === "event") openEvent(route.id);
  else if (route.name === "orders") loadOrders();
  else if (route.name === "tickets") showTickets(route.id);
  else if (route.name === "resale") showResale(route.id);
  else renderFlow();
  if (moved) $(HEADINGS[route.name]).focus();
}

/* The login gates: browsing is open; buying, My orders and My tickets need an account */

let account = { authenticated: false };
let emailEdited = false;

function loginLink(page) {
  return withSearch(page + "?next=" + encodeURIComponent(location.pathname + location.search + location.hash));
}

function paintGates() {
  const out = !account.authenticated;
  $("choose-gate").hidden = !out;
  $("orders-gate").hidden = !out || route.name !== "orders";
  $("tickets-gate").hidden = !out;
  $("resale-gate").hidden = !out;
  for (const gate of ["gate", "orders", "tickets", "resale"]) {
    $(gate + "-login").href = loginLink("login.html");
    $(gate + "-signup").href = loginLink("signup.html");
  }
}

function prefillEmail() {
  const from = $("email-from");
  const known = account.authenticated && account.email;
  if (known && !emailEdited && !$("email").value) $("email").value = account.email;
  from.hidden = !(known && $("email").value === account.email);
}

$("email").addEventListener("input", () => {
  emailEdited = true;
  prefillEmail();
});

/* Events: search, city chips and the grid of cards */

function summarize(list) {
  if (!list || list.length === 0) return { none: true };
  let free = 0;
  let total = 0;
  let lowest = Infinity;
  let lowestOpen = Infinity;
  for (const c of list) {
    free += Math.max(0, c.available);
    total += c.total;
    lowest = Math.min(lowest, c.price);
    if (c.available > 0) lowestOpen = Math.min(lowestOpen, c.price);
  }
  return { from: Number.isFinite(lowestOpen) ? lowestOpen : lowest, soldOut: free === 0, few: free > 0 && (free <= 5 || free <= total * 0.1) };
}

function buildCard(event) {
  const li = el("li", "ecard");
  const box = el("div", "poster-box");
  box.append(poster(event.name), dateBadge(event), el("div", "tags"));
  const body = el("div", "ecard-body");
  const title = el("h3");
  const link = el("a", "", event.name);
  link.href = "#event/" + event.id;
  title.append(link);
  body.append(title, line("calendar", whenText(event, false)), line("pin", venueText(event)));
  const foot = el("div", "ecard-foot");
  foot.append(el("span", "price none", "Checking prices"));
  li.append(box, body, el("div", "perf"), foot);
  cards.set(event.id, { li, tags: box.querySelector(".tags"), foot, event });
  return li;
}

function paintCard(id, failed) {
  const card = cards.get(id);
  if (!card) return;
  card.tags.replaceChildren();
  card.foot.replaceChildren();
  const list = catalog.get(id);
  if (!list) {
    card.foot.append(el("span", "price none", failed ? "Prices are on the event page" : "See prices on the event page"));
    return;
  }
  const sum = summarize(list);
  if (sum.none) {
    card.foot.append(el("span", "price none", "No tickets on sale yet"));
    return;
  }
  if (sum.soldOut) card.tags.append(el("span", "tag", "Sold out"));
  else if (sum.few) card.tags.append(el("span", "tag few", "Few left"));
  card.foot.append(el("span", "from", "From"), el("span", "price", rupiah(sum.from)));
}

async function loadPrices(list) {
  const run = ++priceRun;
  const queue = list.slice(0, PRICE_LOOKUPS);
  for (const event of list.slice(PRICE_LOOKUPS)) paintCard(event.id, false);
  const worker = async () => {
    while (queue.length && run === priceRun) {
      const event = queue.shift();
      const res = await api.categories(event.id);
      if (run !== priceRun) return;
      if (res.status === 200 && Array.isArray(res.body)) {
        catalog.set(event.id, res.body);
        for (const category of res.body) remember(category, event);
        paintCard(event.id, false);
      } else {
        catalog.delete(event.id);
        paintCard(event.id, true);
      }
    }
  };
  await Promise.all(Array.from({ length: PRICE_WORKERS }, worker));
}

function cityList() {
  return [...new Set(events.map((e) => (e.city || "").trim()).filter(Boolean))].sort((a, b) => a.localeCompare(b));
}

function buildChips() {
  const box = $("city-chips");
  const cities = cityList();
  box.replaceChildren();
  box.hidden = cities.length === 0;
  if (filter.city && !cities.includes(filter.city)) filter.city = "";
  for (const city of ["", ...cities]) {
    const chip = el("button", "", city || "All cities");
    chip.type = "button";
    chip.setAttribute("aria-pressed", String(filter.city === city));
    chip.addEventListener("click", () => {
      filter.city = city;
      for (const other of box.children) other.setAttribute("aria-pressed", String(other === chip));
      applyFilter(true);
    });
    box.append(chip);
  }
}

let stateTimer = 0;

function applyFilter(announce) {
  const query = filter.query.trim().toLowerCase();
  let shown = 0;
  for (const event of events) {
    const card = cards.get(event.id);
    if (!card) continue;
    const hit = (!query || event.name.toLowerCase().includes(query) || (event.city || "").toLowerCase().includes(query))
      && (!filter.city || (event.city || "").trim() === filter.city);
    card.li.hidden = !hit;
    if (hit) shown += 1;
  }
  const none = $("event-list").querySelector(".none");
  if (none) none.remove();
  const filtering = query !== "" || filter.city !== "";
  let text;
  if (events.length === 0) {
    text = "There are no events yet. Create one on the Manage events page, or start a rush on the Load test page.";
  } else if (shown === 0) {
    text = "No event matches your search. Clear it or pick another city.";
    const li = el("li", "empty none");
    li.style.gridColumn = "1 / -1";
    li.append(el("p", "big", "No event matches"));
    li.append(el("p", "muted", "Search looks at event names and cities."));
    const clear = el("button", "btn quiet", "Clear the search and city");
    clear.type = "button";
    clear.addEventListener("click", () => {
      filter.query = "";
      filter.city = "";
      $("search").value = "";
      buildChips();
      applyFilter(true);
      $("search").focus();
    });
    li.append(clear);
    $("event-list").append(li);
  } else {
    text = filtering ? plural(shown, "event") + " found." : plural(shown, "event") + ".";
  }
  clearTimeout(stateTimer);
  // Typing changes the list at every key; the spoken count waits for a pause.
  stateTimer = setTimeout(() => {
    $("events-state").textContent = text;
    $("events-state").classList.remove("error");
  }, announce ? 350 : 0);
}

async function loadEvents() {
  const state = $("events-state");
  state.classList.remove("error");
  if (events.length === 0) state.textContent = "Loading the events.";
  const res = await api.events();
  if (res.status === 200 && Array.isArray(res.body)) {
    events = res.body;
    const list = $("event-list");
    list.replaceChildren();
    cards.clear();
    for (const event of events) list.append(buildCard(event));
    buildChips();
    applyFilter(false);
    loadPrices(events);
  } else {
    $("event-list").replaceChildren();
    state.textContent = "Could not load the events (" + problem(res) + "). Try Refresh.";
    state.classList.add("error");
  }
}

/* One event: its details, categories and the choice of tickets */

const categoriesBox = $("categories-box");
const qty = $("qty");

function selected() {
  const checked = categoriesBox.querySelector("input:checked");
  return checked && current ? current.categories.find((c) => c.id === checked.value) : null;
}

const isReserved = (category) => Boolean(category) && category.kind === "RESERVED";
const seatMode = () => document.querySelector('input[name="seat-mode"]:checked').value;
const pickingSeats = (category) => isReserved(category) && seatMode() === "map";
const pickedLabels = () => [...seatMap.picked.values()];

function refreshChoose() {
  const category = selected();
  const reserved = isReserved(category);
  const picking = pickingSeats(category);
  $("seat-box").hidden = !reserved;
  $("seat-picker").hidden = !picking;
  $("together-field").hidden = !reserved || picking;
  $("qty-block").hidden = picking;
  const left = category ? Math.max(0, category.available) : max;
  const cap = Math.max(1, Math.min(max, left));
  qty.max = String(cap);
  $("qty-hint").textContent = "Up to " + max + " tickets per order." + (category ? " " + left + " left in " + category.name + "." : "");
  const count = picking ? seatMap.picked.size : Number(qty.value);
  const valid = Number.isInteger(count) && count >= 1;
  $("total-line").textContent = category && valid ? rupiah(category.price * count) : "";
  $("sum-event").textContent = current ? current.name : "";
  let line = "Pick a category";
  if (category && valid) line = category.name + " × " + plural(count, "ticket") + (picking ? ": " + pickedLabels().join(", ") : "");
  else if (picking) line = category.name + ": no seats picked";
  $("sum-line").textContent = line;
  $("go").textContent = valid ? "Buy " + plural(count, "ticket") : picking ? "Pick seats" : "Buy tickets";
  $("go").disabled = !category || inProgress() || (picking && !valid);
  $("qty-minus").disabled = !valid || count <= 1;
  $("qty-plus").disabled = !category || (valid && count >= cap);
}

/* The seat map of a reserved category. Seats are buttons with one tab stop for the whole map; the arrow keys move. */

const seatButton = (id) => $("seat-map").querySelector('button[data-id="' + id + '"]');

function buildSeats(list) {
  const map = $("seat-map");
  map.replaceChildren();
  let row = null;
  let seatsOfRow = null;
  for (const seat of list) {
    const name = seat.section + "|" + seat.row;
    if (!row || row.dataset.row !== name) {
      row = el("div", "seat-row");
      row.dataset.row = name;
      row.setAttribute("role", "group");
      row.setAttribute("aria-label", "Row " + seat.row + (seat.section ? ", " + seat.section : ""));
      const tag = el("span", "row-name", seat.row);
      tag.setAttribute("aria-hidden", "true");
      seatsOfRow = el("div", "row-seats");
      row.append(tag, seatsOfRow);
      map.append(row);
    }
    const button = el("button", "seat", String(seat.number));
    button.type = "button";
    button.dataset.id = seat.id;
    button.tabIndex = -1;
    seatsOfRow.append(button);
  }
  const first = map.querySelector("button");
  if (first) first.tabIndex = 0;
}

function paintSeats() {
  for (const seat of seatMap.seats) {
    const button = seatButton(seat.id);
    const taken = seat.status !== "AVAILABLE";
    const picked = seatMap.picked.has(seat.id);
    button.setAttribute("aria-pressed", String(picked));
    button.setAttribute("aria-disabled", String(taken));
    button.setAttribute("aria-label", "Seat " + seat.label + (taken ? ", taken" : ", free"));
  }
  $("seat-hint").textContent = "Pick up to " + max + " seats. Row A is nearest the stage. Arrow keys move between seats, Space picks one.";
  $("seat-chosen").textContent = seatMap.picked.size ? "Your seats: " + pickedLabels().join(", ") + "." : "No seats picked yet.";
}

function setPicked(ids) {
  const wanted = new Set(ids);
  seatMap.picked = new Map(seatMap.seats.filter((s) => wanted.has(s.id)).map((s) => [s.id, s.label]));
}

async function loadSeats() {
  const category = selected();
  if (!category || !isReserved(category)) return;
  const eventId = current.id;
  if (seatMap.categoryId !== category.id) {
    seatMap.categoryId = category.id;
    seatMap.seats = [];
    seatMap.picked = new Map();
    $("seat-map").replaceChildren();
    $("seat-chosen").textContent = "";
    $("seat-state").textContent = "Loading the seat map.";
    refreshChoose();
  }
  const res = await api.seats(eventId, category.id);
  if (!current || current.id !== eventId || seatMap.categoryId !== category.id) return;
  if (res.status !== 200 || !Array.isArray(res.body)) {
    if (!seatMap.seats.length) $("seat-state").textContent = "Could not load the seat map (" + problem(res) + "). The page tries again in a moment.";
    return;
  }
  $("seat-state").textContent = "";
  const same = res.body.length === seatMap.seats.length && res.body.every((s, i) => s.id === seatMap.seats[i].id);
  seatMap.seats = res.body;
  if (!same) buildSeats(res.body);
  const lost = res.body.filter((s) => s.status !== "AVAILABLE" && seatMap.picked.has(s.id));
  setPicked([...seatMap.picked.keys()].filter((id) => !lost.some((s) => s.id === id)));
  paintSeats();
  if (lost.length) {
    const text = "Someone else took " + lost.map((s) => s.label).join(", ") + ", so " + (lost.length === 1 ? "it is" : "they are") + " no longer picked.";
    setMessage(text, true);
    say(text);
  }
  refreshChoose();
}

function toggleSeat(id) {
  const seat = seatMap.seats.find((s) => s.id === id);
  if (!seat || seat.status !== "AVAILABLE") return;
  const ids = new Set(seatMap.picked.keys());
  if (ids.has(id)) {
    ids.delete(id);
  } else if (ids.size >= max) {
    setMessage("You can pick up to " + max + " seats per order. Take one off to pick another.", true);
    return;
  } else {
    ids.add(id);
  }
  setMessage("", false);
  setPicked(ids);
  paintSeats();
  refreshChoose();
}

$("seat-map").addEventListener("click", (event) => {
  const button = event.target.closest("button.seat");
  if (button) toggleSeat(button.dataset.id);
});

$("seat-map").addEventListener("keydown", (event) => {
  const from = event.target.closest("button.seat");
  const steps = { ArrowLeft: [0, -1], ArrowRight: [0, 1], ArrowUp: [-1, 0], ArrowDown: [1, 0], Home: [0, -Infinity], End: [0, Infinity] };
  if (!from || !steps[event.key]) return;
  event.preventDefault();
  const rows = [...$("seat-map").querySelectorAll(".row-seats")];
  const at = rows.indexOf(from.parentElement);
  const column = [...from.parentElement.children].indexOf(from);
  const [down, along] = steps[event.key];
  const row = rows[Math.min(rows.length - 1, Math.max(0, at + down))];
  const next = row.children[Math.min(row.children.length - 1, Math.max(0, column + along))];
  next.focus();
});

// The tab stop follows the focus, so tabbing back into the map returns to the same seat.
$("seat-map").addEventListener("focusin", (event) => {
  if (!event.target.matches("button.seat")) return;
  for (const other of $("seat-map").querySelectorAll('button[tabindex="0"]')) other.tabIndex = -1;
  event.target.tabIndex = 0;
});

for (const input of document.querySelectorAll('input[name="seat-mode"]')) {
  input.addEventListener("change", () => {
    setMessage("", false);
    refreshChoose();
  });
}

function buildCategories() {
  const list = current.categories;
  const key = list.map((c) => c.id).join(",");
  if (categoriesBox.dataset.key !== key) {
    const before = selected();
    categoriesBox.dataset.key = key;
    categoriesBox.replaceChildren(categoriesBox.firstElementChild);
    for (const category of list) {
      const label = el("label", "cat");
      const input = el("input");
      input.type = "radio";
      input.name = "category";
      input.value = category.id;
      input.addEventListener("change", () => {
        refreshChoose();
        loadSeats();
      });
      label.append(input, el("span", "name", category.name), el("span", "cost"), el("span", "left"));
      label.dataset.id = category.id;
      categoriesBox.append(label);
    }
    const keep = before && categoriesBox.querySelector('input[value="' + before.id + '"]');
    if (keep) keep.checked = true;
  }
  for (const category of list) {
    const label = categoriesBox.querySelector('label[data-id="' + category.id + '"]');
    const input = label.querySelector("input");
    const soldOut = category.available <= 0;
    input.disabled = soldOut;
    if (soldOut && input.checked) input.checked = false;
    label.classList.toggle("off", soldOut);
    label.querySelector(".cost").textContent = rupiah(category.price);
    const left = label.querySelector(".left");
    left.replaceChildren();
    if (soldOut) {
      left.append("Sold out");
    } else if (category.available <= 5 || category.available <= category.total * 0.1) {
      left.append(el("strong", "", "Few left: " + category.available));
    } else {
      left.append(category.available + " left");
    }
    if (isReserved(category)) left.append(", numbered seats");
  }
  if (!selected()) {
    const first = list.find((c) => c.available > 0);
    if (first) categoriesBox.querySelector('input[value="' + first.id + '"]').checked = true;
  }
  refreshChoose();
}

function showChoose(show) {
  $("choose").hidden = !show;
  $("summary").hidden = !show;
}

async function loadCategories() {
  const id = current.id;
  const res = await api.categories(id);
  if (!current || current.id !== id) return;
  const state = $("event-state");
  if (res.status === 200 && Array.isArray(res.body)) {
    current.categories = res.body;
    catalog.set(id, res.body);
    const event = eventById(id) || { id, name: current.name };
    for (const category of res.body) remember(category, event);
    if (res.body.length === 0) {
      state.textContent = "This event has no ticket categories yet. Add some on the Manage events page.";
      showChoose(false);
      return;
    }
    state.textContent = inProgress() ? "You have a checkout in progress. Open Checkout to finish it or stop it before buying again." : "";
    showChoose(true);
    buildCategories();
    loadSeats();
  } else if (res.status === 404) {
    state.textContent = "This event does not exist any more.";
    showChoose(false);
  } else if (!current.categories.length) {
    state.textContent = "Could not load the categories (" + problem(res) + "). The page tries again in a moment.";
    showChoose(false);
  }
}

function paintEventHead(event) {
  $("event-h").textContent = event.name;
  const banner = $("event-banner");
  banner.replaceChildren(poster(event.name), dateBadge(event));
  const facts = $("event-facts");
  facts.replaceChildren();
  const date = el("li");
  date.append(ICONS.calendar(), el("span", instant(event.startsAt) ? "" : "fine", whenText(event, true)));
  const venue = el("li");
  venue.append(ICONS.pin(), el("span", event.venue || event.city ? "" : "fine", venueText(event)));
  facts.append(date, venue);
  const about = $("event-about");
  about.textContent = event.description || "No description has been added for this event yet.";
  about.className = event.description ? "" : "muted";
  document.title = event.name + " | Rebut tickets";
}

async function openEvent(id) {
  if (!current || current.id !== id) {
    current = { id, name: "", categories: [] };
    categoriesBox.dataset.key = "";
    showChoose(false);
    $("event-state").textContent = "Loading the tickets.";
    $("choose-message").textContent = "";
    $("event-h").textContent = "";
    $("event-banner").replaceChildren();
    $("event-facts").replaceChildren();
    $("event-about").textContent = "";
  }
  let found = eventById(id);
  if (!found) {
    const one = await api.event(id);
    if (!current || current.id !== id) return;
    if (one.status === 200 && one.body && one.body.id) {
      found = one.body;
    } else {
      const res = await api.events();
      if (res.status === 200 && Array.isArray(res.body)) events = res.body;
      found = eventById(id);
    }
  }
  current.name = found ? found.name : "Event";
  paintEventHead(found || { id, name: "Event" });
  loadCategories();
  showOffers(id);
}

function setMessage(text, isError) {
  const node = $("choose-message");
  node.textContent = text;
  node.className = isError ? "message error" : "message";
}

$("choose").addEventListener("submit", async (event) => {
  event.preventDefault();
  account = await session();
  if (!account.authenticated) {
    paintGates();
    setMessage("Log in or sign up first. Then you can buy.", true);
    $("gate-login").focus();
    return;
  }
  if (inProgress()) return setMessage("You have a checkout in progress. Open Checkout to finish it or stop it first.", true);
  const category = selected();
  if (!category) return setMessage("Pick a category first.", true);
  const picking = pickingSeats(category);
  const count = picking ? seatMap.picked.size : Number(qty.value);
  if (picking && count === 0) return setMessage("Pick at least one seat on the map.", true);
  if (!Number.isInteger(count) || count < 1 || count > max) return setMessage("Pick between 1 and " + max + " tickets.", true);
  // Picked seats are free on the map, which is fresher than the category list, so Inventory decides about them.
  if (!picking && count > category.available) return setMessage("Only " + category.available + " left in " + category.name + ".", true);
  const email = $("email").value.trim();
  if (email && (email.length > EMAIL_MAX || !EMAIL_SHAPE.test(email))) {
    return setMessage("That does not look like an email address. Use name@example.com or leave it empty.", true);
  }
  setMessage("", false);
  flow = { step: "queue", key: newKey(), eventId: current.id, eventName: current.name, categoryId: category.id,
    categoryName: category.name, quantity: count, token: "", email: email || null, paying: false,
    paid: false, status: null, skew: 0, placedAt: 0, stopped: false, amount: null, estimate: category.price * count,
    holdEnds: 0, orderId: null, room: null };
  if (picking) {
    flow.seatIds = [...seatMap.picked.keys()];
    flow.seats = pickedLabels();
    seatMap.picked = new Map();
    paintSeats();
  } else if (isReserved(category)) {
    flow.bestAvailable = true;
    flow.together = $("together").checked;
  }
  showLobby(null);
  $("q-place").textContent = "Joining the line";
  $("q-wait").textContent = "";
  say("Joining the waiting room.");
  go("#checkout");
  journey(flow);
});

qty.addEventListener("input", refreshChoose);

$("qty-minus").addEventListener("click", () => {
  qty.value = String(Math.max(1, (Number(qty.value) || 1) - 1));
  refreshChoose();
});

$("qty-plus").addEventListener("click", () => {
  qty.value = String(Math.min(Number(qty.max) || max, (Number(qty.value) || 0) + 1));
  refreshChoose();
});

/* Checkout */

function currentStep(f) {
  if (f.step === "queue") return f.room ? "room" : "hold";
  if (f.step === "placing") return "hold";
  if (f.step === "order") return (f.status || "PENDING") === "PENDING" ? "hold" : "pay";
  return "result";
}

function renderSteps(f) {
  const list = $("steps");
  list.hidden = !f;
  if (!f) {
    list.dataset.key = "";
    return;
  }
  const keys = ["tickets"];
  if (f.room) keys.push("room");
  keys.push("hold", "pay", "result");
  const labels = { tickets: "Tickets", room: "Waiting room", hold: "Hold", pay: "Payment", result: "Result" };
  const now = currentStep(f);
  const ended = f.step === "done";
  const good = ended && f.status === "CONFIRMED";
  const key = keys.join(",") + "|" + now + "|" + ended + "|" + good;
  if (list.dataset.key === key) return;
  list.dataset.key = key;
  list.replaceChildren();
  const at = keys.indexOf(now);
  keys.forEach((k, i) => {
    const li = el("li");
    const dot = el("span", "dot");
    const spoken = el("span", "sr-only");
    if (i < at || (k === "result" && good)) {
      li.className = "done";
      dot.append(ICONS.check());
      spoken.textContent = ", done";
    } else if (k === "result" && ended) {
      li.className = "bad";
      dot.append(ICONS.cross());
      spoken.textContent = ", ended without tickets";
    } else if (i === at) {
      li.className = "current";
      dot.textContent = String(i + 1);
      spoken.textContent = ", current step";
    } else {
      dot.textContent = String(i + 1);
    }
    if (i === at) li.setAttribute("aria-current", "step");
    li.append(dot, el("span", "", labels[k]), spoken);
    list.append(li);
  });
}

const seatText = (seats) => (Array.isArray(seats) ? seats.join(", ") : "");

function renderSummary(f) {
  const aside = $("co-summary");
  aside.hidden = !f;
  if (!f) {
    aside.dataset.key = "";
    return;
  }
  const event = eventById(f.eventId || labelOf(f.categoryId).eventId);
  const key = (f.orderId || f.key || "") + "|" + f.categoryId + "|" + (event ? "e" : "-") + "|" + seatText(f.seats);
  if (aside.dataset.key !== key) {
    aside.dataset.key = key;
    const name = f.eventName || "Event";
    const box = el("div", "poster-box");
    box.append(poster(name));
    const inner = el("div", "inner");
    const heading = el("h2", "", "Your order");
    heading.id = "co-summary-h";
    inner.append(heading, el("p", "sum-event", name), el("p", "sum-line", f.categoryName + " × " + plural(f.quantity, "ticket")));
    if (seatText(f.seats)) inner.append(el("p", "sum-line", "Seats " + seatText(f.seats)));
    if (event) inner.append(line("calendar", whenText(event, true)), line("pin", venueText(event)));
    const total = el("p", "sum-total");
    const amount = el("strong");
    amount.id = "co-total";
    total.append(el("span", "", "Total"), amount);
    inner.append(total);
    aside.replaceChildren(box, inner);
  }
  const shown = f.amount !== null && f.amount !== undefined ? f.amount : f.estimate;
  $("co-total").textContent = typeof shown === "number" ? rupiah(shown) : "";
}

function ticketFor(f) {
  return { id: f.orderId, status: f.status, eventId: f.eventId || labelOf(f.categoryId).eventId, eventName: f.eventName,
    category: f.categoryName, quantity: f.quantity, amount: f.amount, holdEnds: f.holdEnds, code: f.code, seats: f.seats,
    reason: f.reason };
}

// A ticket card. The bars on a confirmed one are decoration for the demo and say so; they encode nothing.
function buildTicket(t, tag, actions, explain) {
  const root = el(tag, "eticket");
  const event = eventById(t.eventId);
  const main = el("div", "et-main");
  const top = el("div", "et-top");
  const box = el("div", "poster-box");
  box.append(poster(t.eventName || "Event"));
  const text = el("div");
  text.append(el("span", chipClass(t.status), t.status));
  const title = el("h3");
  if (t.eventId) {
    const link = el("a", "", t.eventName || "Event");
    link.href = "#event/" + t.eventId;
    title.append(link);
  } else {
    title.textContent = t.eventName || "Event";
  }
  text.append(title, el("p", "muted", t.category + ", " + plural(t.quantity, "ticket")));
  top.append(box, text);
  main.append(top);
  const details = el("dl", "et-details");
  const add = (term, value) => details.append(el("dt", "", term), el("dd", "", value));
  add("Date", event ? whenText(event, true) : "Not shown here");
  if (event) add("Venue", venueText(event));
  if (seatText(t.seats)) add("Seats", seatText(t.seats));
  if (typeof t.amount === "number") add("Total", rupiah(t.amount));
  if (t.status === "HELD" && t.code) add("Payment code", groupCode(t.code));
  add("Order", t.id.slice(0, 8));
  main.append(details);
  if (explain) main.append(el("p", "", explainFor(t.status, t.reason)));
  if (actions) main.append(actions);
  const stub = el("div", "et-stub");
  if (t.status === "CONFIRMED") {
    stub.append(demoBars(t.id), el("p", "fine", "Demo code. Not a real ticket and not scannable."));
  } else if (t.status === "HELD" && t.holdEnds) {
    stub.append(el("p", "fine", "Hold ends at"), el("p", "big-time", new Date(t.holdEnds).toLocaleTimeString("en-GB", { hour: "2-digit", minute: "2-digit", second: "2-digit" })));
  } else {
    stub.append(el("p", "fine", FINAL.has(t.status) || t.status === "EXPIRED" ? "No ticket issued." : "Ticket after payment."));
  }
  root.append(main, stub);
  return root;
}

function renderFlow() {
  const f = flow;
  const hadFocus = $("view-checkout").contains(document.activeElement);
  showResume();
  renderSteps(f);
  renderSummary(f);
  showDrawCheck(f);
  const queue = $("step-queue");
  const order = $("step-order");
  if (!f) {
    queue.hidden = true;
    order.hidden = true;
    $("checkout-what").textContent = "Nothing to check out. Pick an event and its tickets first.";
    return;
  }
  const where = f.eventName ? f.eventName + ", " : "";
  $("checkout-what").textContent = where + f.categoryName + ", " + plural(f.quantity, "ticket");
  if (f.step === "queue") {
    queue.hidden = false;
    order.hidden = true;
    return;
  }
  queue.hidden = true;
  order.hidden = false;
  const status = f.status || "PENDING";
  $("o-status").textContent = f.step === "placing" ? "PLACING" : status;
  $("o-status").className = f.step === "placing" ? "chip wait" : chipClass(status);
  let explain = explainFor(status, f.reason);
  if (f.step === "placing") explain = "Placing the order.";
  if (status === "EXPIRED" && f.paid && !f.stopped) {
    explain += followMs === null ? " The page keeps checking until the payment is settled."
      : " The page keeps checking for a refund until " + clock(followMs) + " (minutes:seconds) after the order was placed.";
  }
  if (f.stopped) {
    explain += " This page stopped following the order after " + clock(followMs) + " (minutes:seconds), the same limit the demo service uses. "
      + "The order was still " + status + " then, so a refund, if one was due, is not shown here.";
  }
  $("o-explain").textContent = explain;

  const held = f.step === "order" && status === "HELD" && f.holdEnds;
  $("o-hold").hidden = !held;
  clearInterval(f.hold);
  if (held) {
    const tick = () => {
      $("o-timer").textContent = clock(f.holdEnds - (Date.now() + f.skew));
    };
    tick();
    f.hold = setInterval(tick, 1000);
  }

  const details = [];
  if (f.amount !== null && f.amount !== undefined) details.push(rupiah(f.amount));
  if (seatText(f.seats)) details.push("seats " + seatText(f.seats));
  if (f.orderId) details.push("order " + f.orderId.slice(0, 8));
  $("o-details").textContent = details.join(", ");

  const payable = f.step === "order" && status === "HELD" && !f.paid;
  const amount = f.amount !== null && f.amount !== undefined ? f.amount : f.estimate;
  const showCode = payable && Boolean(f.code);
  $("code-box").hidden = !showCode;
  if (showCode) {
    $("code-value").textContent = groupCode(f.code);
    $("code-amount").textContent = typeof amount === "number" ? rupiah(amount) : "";
    $("code-deadline").textContent = f.codeEnds ? new Date(f.codeEnds).toLocaleTimeString("en-GB", { hour: "2-digit", minute: "2-digit", second: "2-digit" }) : "";
    $("code-pay").href = withSearch("pay.html?code=" + f.code);
  }
  $("pay-form").hidden = !payable;
  $("cards-legend").textContent = showCode ? "Or pay right here with a test card" : "Pay with a test card";
  $("pay-go").className = showCode ? "btn big" : "btn accent big";
  $("pay-go").textContent = typeof amount === "number" ? "Pay " + rupiah(amount) + " with this test card" : "Pay with this test card";
  $("pay-go").disabled = f.paying || f.cancelling;
  for (const input of $("cards-box").querySelectorAll("input")) input.disabled = f.paying || f.cancelling;
  $("o-cancel").hidden = !payable;
  $("o-cancel").disabled = f.paying || f.cancelling;
  const done = f.step === "done";
  $("o-again").hidden = !done;
  $("o-leave").hidden = done;
  const ticket = $("o-ticket");
  const wantTicket = done && status === "CONFIRMED" && f.orderId;
  ticket.hidden = !wantTicket;
  $("o-mine").hidden = !wantTicket;
  if (wantTicket && ticket.dataset.key !== f.orderId) {
    ticket.dataset.key = f.orderId;
    ticket.replaceChildren(buildTicket(ticketFor(f), "div", null, false));
  } else if (!wantTicket) {
    ticket.dataset.key = "";
    ticket.replaceChildren();
  }
  // Pay, Cancel and a finished order disable or hide the button that had focus; the status is what the person wants to hear next.
  if (hadFocus && focusLost()) $("o-status-line").focus();
}

function note(f, status, view) {
  f.status = status;
  if (view) {
    if (view.amount !== null && view.amount !== undefined) f.amount = view.amount;
    if (view.holdExpiresAt) {
      f.holdEnds = Date.parse(view.holdExpiresAt);
      f.skew = view.serverTime ? view.serverTime - Date.now() : 0;
    }
    if (view.paymentCode) f.code = view.paymentCode;
    if (view.paymentExpiresAt) f.codeEnds = Date.parse(view.paymentExpiresAt);
    if (seatText(view.seats)) f.seats = view.seats;
    if (view.failureReason) f.reason = view.failureReason;
  }
}

function finish(f, status) {
  stopTimers(f);
  f.step = "done";
  f.status = status;
  $("q-limit").textContent = "";
  $("o-limit").textContent = "";
  renderFlow();
  if (current) refreshChoose();
  say("Order " + status + ". " + explainFor(status, f.reason));
}

// The order is not final but the follow limit has passed, so the page says it stopped instead of going on silently.
function stopFollowing(f, status) {
  stopTimers(f);
  f.step = "done";
  f.stopped = true;
  f.status = status;
  $("o-limit").textContent = "";
  renderFlow();
  if (current) refreshChoose();
  say("Stopped following the order. It was " + status + ".");
}

function fail(f, text) {
  clear();
  setMessage(text, true);
  say(text);
  if (route.name === "checkout") go(f.eventId ? "#event/" + f.eventId : "#events");
}

// Drops the checkout, so the next purchase starts clean.
function clear() {
  if (flow) stopTimers(flow);
  flow = null;
  $("q-limit").textContent = "";
  $("o-limit").textContent = "";
  renderFlow();
  if (current) refreshChoose();
}

// Before the sale opens there is no place to show, so the lobby's sentence stands in for the numbers.
function showLobby(view) {
  const text = view
    ? "The sale opens at " + opening(view.opensAt) + "; everyone who joins before then gets a random place in line. Keep this page open, it asks again by itself."
    : "";
  const commitment = (view && view.drawCommitment) || "";
  $("q-commit-value").textContent = commitment;
  $("q-commit").hidden = !commitment;
  const node = $("q-lobby");
  // Setting the same words again would have a screen reader read them at every poll.
  if (node.textContent !== text) node.textContent = text;
  node.hidden = !text;
  $("q-numbers").hidden = !!text;
  $("q-guess").hidden = !!text;
}

/* Checking the draw */

// There once an answer has carried the seed, and emptied for each new purchase.
function showDrawCheck(f) {
  const box = $("draw-check");
  const key = f && f.draw ? f.key : "";
  if ((box.dataset.flow || "") !== key) {
    box.dataset.flow = key;
    box.open = false;
    $("draw-record").hidden = true;
    $("draw-state").textContent = "";
  }
  box.hidden = !key;
}

$("draw-check").addEventListener("toggle", async () => {
  const f = flow;
  if (!f || !$("draw-check").open) return;
  const state = $("draw-state");
  $("draw-record").hidden = true;
  state.textContent = "Reading the draw.";
  const res = await api.draw(f.eventId);
  if (flow !== f) return;
  if (res.status === 401) recheckSession();
  if (res.status !== 200 || !res.body || !res.body.drawn) {
    state.textContent = res.status === 404
      ? "The draw can be read only while the waiting room is open, and it has been closed."
      : "Could not read the draw (" + problem(res) + "). Close this and open it again to retry.";
    return;
  }
  const draw = res.body;
  $("draw-commitment").textContent = draw.drawCommitment;
  $("draw-seen").textContent = f.commitment || "";
  $("draw-seen").hidden = $("draw-seen-label").hidden = !f.commitment;
  $("draw-seed").textContent = draw.drawSeed;
  $("draw-order").replaceChildren(...draw.lobby.map((place) =>
    el("li", place.you ? "hex own" : "hex", place.buyerHash + (place.you ? " (your entry)" : ""))));
  state.textContent = plural(draw.lobbySize, "buyer") + " in the draw.";
  $("draw-record").hidden = false;
});

// A queue event is what the poll would answer, so the queue takes it in the poll's place.
function followQueue(f) {
  if (!api.queueStream || f.stream) return;
  listen(f, api.queueStream(f.eventId), "queue", (view) => {
    f.told = view;
    // The server ends the stream after anything but these two; closing it here keeps EventSource from opening it again.
    if (view.status !== "WAITING" && view.status !== "LOBBY") closeStream(f);
    hear(f);
  });
}

// What the stream last said, or else the answer to a poll.
function lookAtQueue(f) {
  const told = f.told;
  f.told = null;
  return told ? { status: 200, body: told } : api.me(f.eventId);
}

// True once a token is in hand, or none is needed because the event has no room.
async function queue(f) {
  let joining = true;
  closeStream(f);
  while (alive(f)) {
    if (joining) f.told = null;
    f.news = false;
    const res = joining ? await api.join(f.eventId) : await lookAtQueue(f);
    if (!alive(f)) return false;
    if (res.status === 200 && res.body) {
      const view = res.body;
      if (view.status !== "WAITING" && view.status !== "LOBBY") closeStream(f);
      $("q-limit").textContent = "";
      showLobby(view.status === "LOBBY" ? view : null);
      // Kept, so the draw can be compared with what was promised before it.
      if (view.status === "LOBBY") f.commitment = view.drawCommitment;
      if (view.drawSeed) f.draw = true;
      if (view.status === "ADMITTED") {
        f.token = view.admissionToken;
        f.room = true;
        return true;
      }
      if (view.status === "CLOSED") {
        f.token = "";
        f.room = false;
        return true;
      }
      if (view.status === "SOLD_OUT") {
        finish(f, "SOLD_OUT");
        return false;
      }
      if (view.status === "LOBBY") {
        f.room = true;
        renderFlow();
        joining = false;
        followQueue(f);
        await rest(f, Math.max(1, view.pollAfterSeconds || 1) * 1000);
      } else if (view.status === "WAITING") {
        f.room = true;
        renderFlow();
        $("q-place").textContent = view.position === 1 ? "Next to be let in" : "Number " + view.position + " in line";
        $("q-wait").textContent = "about " + plural(view.estimatedWaitSeconds, "second") + " (a guess)";
        joining = false;
        followQueue(f);
        await rest(f, Math.max(1, view.pollAfterSeconds || 1) * 1000);
      } else {
        // NOT_IN_QUEUE: the place was dropped, so join again at the back.
        $("q-place").textContent = "Your place was dropped. Joining again at the back.";
        $("q-wait").textContent = "";
        joining = true;
        await pause(f, 500);
      }
    } else if (res.status === 429) {
      await limitedWait(f, res, $("q-limit"));
    } else if (res.status === 401) {
      recheckSession();
      fail(f, "Log in to buy tickets.");
      return false;
    } else if (res.status === 409 || res.status === 400 || res.status === 404) {
      fail(f, problem(res));
      return false;
    } else {
      $("q-limit").textContent = res.status === 503
        ? "The waiting room is not available right now (503). Trying again."
        : "Could not reach the waiting room (" + problem(res) + "). Trying again.";
      await pause(f, Math.max(1, res.retryAfter || 2) * 1000);
    }
  }
  return false;
}

// "ordered", "requeue" (the token was refused) or "stop".
async function place(f) {
  f.step = "placing";
  renderFlow();
  while (alive(f)) {
    const res = await api.order(f.eventId, { categoryId: f.categoryId, quantity: f.quantity,
      admissionToken: f.token || undefined, idempotencyKey: f.key, email: f.email || undefined,
      seatIds: f.seatIds, bestAvailable: f.bestAvailable, together: f.together });
    if (!alive(f)) return "stop";
    if (res.status === 202 && res.body) {
      f.orderId = res.body.orderId;
      f.placedAt = Date.now();
      f.step = "order";
      note(f, res.body.status || "PENDING");
      $("o-limit").textContent = "";
      renderFlow();
      say("Order placed.");
      return "ordered";
    }
    if (res.status === 403 && f.token) {
      // The token ran out or was refused: back to the end of the line.
      f.step = "queue";
      f.token = "";
      $("q-place").textContent = "Your admission token was refused. Joining again at the back.";
      $("q-wait").textContent = "";
      renderFlow();
      return "requeue";
    }
    if (res.status === 409 && res.body && res.body.orderStatus === "SOLD_OUT") {
      finish(f, "SOLD_OUT");
      return "stop";
    }
    if (res.status === 429) {
      await limitedWait(f, res, $("o-limit"));
    } else if (res.status === 401) {
      recheckSession();
      fail(f, "Log in to buy tickets.");
      return "stop";
    } else if (res.status === 400 || res.status === 409 || res.status === 403 || res.status === 404 || res.status === 422) {
      fail(f, problem(res));
      return "stop";
    } else {
      // The same idempotency key goes out again, so trying again cannot place a second order.
      $("o-limit").textContent = "Could not place the order (" + problem(res) + "). Trying again with the same key, so no second order can be placed.";
      await pause(f, 2000);
    }
  }
  return "stop";
}

// A status event only says when to read the order: the answer has what the page shows, the payment code among it.
function followStream(f) {
  if (!api.orderStream) return;
  listen(f, api.orderStream(f.orderId), "status", ({ status }) => {
    // The server ends the stream after these; closing it here keeps EventSource from opening it again.
    if (FINAL.has(status) || status === "EXPIRED") closeStream(f);
    if (status !== f.status) hear(f);
  });
}

async function follow(f) {
  followStream(f);
  while (alive(f)) {
    f.news = false;
    const res = await api.get(f.orderId);
    if (!alive(f)) return;
    if (res.status === 200 && res.body) {
      const view = res.body;
      const before = f.status;
      note(f, view.status, view);
      $("o-limit").textContent = "";
      if (view.status !== before) say("Order " + view.status + ".");
      if (FINAL.has(view.status) || (view.status === "EXPIRED" && !f.paid)) {
        finish(f, view.status);
        return;
      }
      if (followMs !== null && Date.now() - f.placedAt > followMs) {
        stopFollowing(f, view.status);
        return;
      }
      renderFlow();
      await rest(f, view.status === "HELD" && !f.paid ? 2000 : 1000);
    } else if (res.status === 429) {
      await limitedWait(f, res, $("o-limit"));
    } else if (res.status === 401) {
      recheckSession();
      fail(f, "You were logged out. Log in again and open My orders to see this order.");
      return;
    } else if (res.status === 404) {
      fail(f, "The gateway does not know this order any more.");
      return;
    } else {
      $("o-limit").textContent = "Could not read the order (" + problem(res) + "). Trying again.";
      await pause(f, 2000);
    }
  }
}

async function journey(f) {
  let again = true;
  while (again && alive(f)) {
    if (!(await queue(f))) return;
    const outcome = await place(f);
    if (outcome === "ordered") return follow(f);
    again = outcome === "requeue";
  }
}

// Wakes the follower so a new status shows without waiting out its pause.
function nudge(f) {
  clearTimeout(f.timer);
  const wake = f.wake;
  f.wake = null;
  if (wake) wake();
}

async function pay(f) {
  // The button goes off before the call, so a double click cannot send two payments.
  if (f.paying || f.paid || f.cancelling) return;
  f.paying = true;
  renderFlow();
  const card = $("cards-box").querySelector("input:checked").value;
  const res = await api.pay(f.orderId, card);
  if (!alive(f)) return;
  if (res.status === 202) {
    f.paid = true;
    f.paying = false;
    say("Payment sent.");
    renderFlow();
    nudge(f);
    return;
  }
  if (res.status === 429) {
    await limitedWait(f, res, $("o-limit"));
    if (alive(f)) {
      f.paying = false;
      renderFlow();
    }
    return;
  }
  f.paying = false;
  if (res.status === 401) recheckSession();
  $("o-limit").textContent = res.status === 409 ? problem(res)
    : "The payment could not be sent (" + problem(res) + "). Trying again is safe: paying twice for one order never charges twice.";
  renderFlow();
  nudge(f);
}

async function cancelCurrent(f) {
  if (f.paying || f.paid || f.cancelling) return;
  f.cancelling = true;
  renderFlow();
  const res = await api.cancel(f.orderId);
  if (!alive(f)) return;
  f.cancelling = false;
  if (res.status === 401) recheckSession();
  if (res.status === 200) {
    note(f, "CANCELLED", res.body || undefined);
    finish(f, "CANCELLED");
    return;
  }
  $("o-limit").textContent = res.status === 429
    ? "The gateway is limiting this browser tab (429). Try again in " + plural(res.retryAfter || 2, "second") + "."
    : problem(res);
  renderFlow();
  nudge(f);
}

$("pay-form").addEventListener("submit", (event) => {
  event.preventDefault();
  if (flow) pay(flow);
});

$("o-cancel").addEventListener("click", () => {
  if (flow) cancelCurrent(flow);
});

$("code-copy").addEventListener("click", async () => {
  const status = $("code-status");
  const code = flow && flow.code ? flow.code : "";
  try {
    await navigator.clipboard.writeText(code);
    status.className = "message";
    status.textContent = "Code copied.";
  } catch (e) {
    status.className = "message error";
    status.textContent = "Could not copy. Select the code and copy it by hand.";
  }
});

$("q-stop").addEventListener("click", () => {
  clear();
  setMessage("You stopped waiting. The room drops your place when the page stops asking.", false);
  say("Stopped waiting.");
  go(current ? "#event/" + current.id : "#events");
});

$("o-leave").addEventListener("click", () => {
  clear();
  say("Stopped following the order.");
  go("#orders");
});

$("o-again").addEventListener("click", () => {
  const eventId = flow ? flow.eventId || labelOf(flow.categoryId).eventId : null;
  clear();
  go(eventId ? "#event/" + eventId : "#events");
});

function buildCards(box, group, explains) {
  box.append(el("p", "test-note", "These are test cards for a fake bank. No real card number is asked for and no real money moves."));
  for (const card of CARDS) {
    const label = el("label", "method");
    const input = el("input");
    input.type = "radio";
    input.name = group;
    input.value = card.id;
    input.checked = card.id === "ok";
    const icon = el("span", "card-ico");
    icon.append(ICONS.card());
    const name = el("span", "name");
    name.append(card.name, el("small", "", "Test card"));
    label.append(input, icon, name, el("span", "desc", card[explains]));
    box.append(label);
  }
}

/* My orders, as ticket cards */

const idOf = (order) => order.orderId || order.id;

async function loadOrders() {
  const state = $("orders-state");
  state.classList.remove("error");
  account = await session();
  paintGates();
  if (!account.authenticated) {
    rows = [];
    rowsKey = "";
    $("order-list").replaceChildren();
    state.textContent = "Log in to see your orders.";
    return;
  }
  const res = await api.orders();
  if (route.name !== "orders") return;
  if (res.status === 401) {
    recheckSession();
    return;
  }
  if (res.status === 200 && Array.isArray(res.body)) {
    rows = res.body;
    if (events.length === 0) {
      const found = await api.events();
      if (found.status === 200 && Array.isArray(found.body)) events = found.body;
      if (route.name !== "orders") return;
    }
    renderOrders();
    state.textContent = rows.length === 0 ? "No orders yet." : plural(rows.length, "order") + ".";
    lookUpNames();
  } else {
    state.textContent = "Could not load your orders (" + problem(res) + "). Try Refresh.";
    state.classList.add("error");
  }
}

function renderOrders() {
  const key = rows.map((o) => idOf(o) + ":" + o.status + ":" + seatText(o.seats) + ":" + (names.has(o.categoryId) ? "n" : "") + (eventById(labelOf(o.categoryId).eventId) ? "e" : "")).join("|")
    + "#" + [...rowMessages].join("|");
  if (key === rowsKey) return;
  rowsKey = key;
  const focused = document.activeElement && document.activeElement.dataset ? document.activeElement.dataset.focusKey : null;
  const list = $("order-list");
  list.replaceChildren();
  if (rows.length === 0) {
    const li = el("li", "empty");
    li.append(el("p", "big", "You have no orders yet"));
    li.append(el("p", "muted", "Orders show up here with their status, and a held order can be paid or cancelled."));
    const browse = el("a", "btn", "Browse events");
    browse.href = "#events";
    li.append(browse);
    list.append(li);
    return;
  }
  for (const order of rows) {
    const id = idOf(order);
    const label = labelOf(order.categoryId);
    const holdEnds = order.status === "HELD" ? instant(order.holdExpiresAt) : null;
    const actions = el("div", "row");
    if (!FINAL.has(order.status) && order.status !== "EXPIRED") {
      const open = el("button", order.status === "HELD" ? "btn accent small" : "btn quiet small", order.status === "HELD" ? "Pay for this order" : "Follow this order");
      open.type = "button";
      open.dataset.focusKey = "open-" + id;
      open.addEventListener("click", () => openOrder(order));
      actions.append(open);
    }
    if (order.status === "HELD" && order.paymentCode) {
      const rebutPay = el("a", "btn quiet small", "Pay with Rebut Pay");
      rebutPay.href = withSearch("pay.html?code=" + order.paymentCode);
      // A simulated visit keeps its orders in this tab only, so there Rebut Pay opens in this tab too.
      if (!simulated) {
        rebutPay.target = "_blank";
        rebutPay.rel = "noopener";
        rebutPay.append(el("span", "sr-only", " (opens in a new tab)"));
      }
      actions.append(rebutPay);
    }
    if (order.status === "HELD") {
      const cancel = el("button", "btn danger small", "Cancel this order");
      cancel.type = "button";
      cancel.dataset.focusKey = "cancel-" + id;
      cancel.addEventListener("click", () => cancelRow(order, cancel));
      actions.append(cancel);
    }
    const wrap = el("div");
    if (actions.children.length) wrap.append(actions);
    const message = el("p", "message", rowMessages.get(id) || "");
    message.setAttribute("role", "status");
    wrap.append(message);
    list.append(buildTicket({ id, status: order.status, eventId: label.eventId, eventName: label.event, category: label.category,
      quantity: order.quantity, amount: order.amount, holdEnds: holdEnds ? holdEnds.getTime() : 0, code: order.paymentCode,
      seats: order.seats, reason: order.failureReason }, "li", wrap, true));
  }
  if (focused) {
    const again = list.querySelector('[data-focus-key="' + focused + '"]');
    if (again) again.focus();
  }
}

async function cancelRow(order, button) {
  const id = idOf(order);
  button.disabled = true;
  rowMessages.set(id, "Cancelling.");
  rowsKey = "";
  renderOrders();
  const res = await api.cancel(id);
  if (res.status === 401) recheckSession();
  if (res.status === 200) {
    rowMessages.set(id, "Cancelled. The tickets went back on sale and no money moved.");
    say("Order cancelled.");
  } else {
    rowMessages.set(id, res.status === 429
      ? "The gateway is limiting this browser tab (429). Try again in " + plural(res.retryAfter || 2, "second") + "."
      : problem(res));
  }
  rowsKey = "";
  await loadOrders();
  renderOrders();
}

function openOrder(order) {
  const id = idOf(order);
  if (inProgress() && flow.orderId !== id) {
    rowMessages.set(id, "Another order is open in Checkout. Finish it or stop following it first.");
    rowsKey = "";
    renderOrders();
    return;
  }
  if (!flow || flow.orderId !== id) {
    const label = labelOf(order.categoryId);
    const f = { step: "order", key: null, eventId: label.eventId, eventName: label.event, categoryId: order.categoryId,
      categoryName: label.category, quantity: order.quantity, token: "", email: null, paying: false,
      paid: order.status !== "HELD", status: order.status, skew: 0, placedAt: Date.now(), stopped: false, amount: null,
      estimate: null, holdEnds: 0, orderId: id, room: false };
    note(f, order.status, order);
    flow = f;
    renderFlow();
    follow(f);
  }
  go("#checkout");
}

// The list names categories by id, so the names are looked up once per id in the newest events.
async function lookUpNames() {
  const missing = new Set(rows.map((o) => o.categoryId).filter((id) => id && !names.has(id) && !triedNames.has(id)));
  if (missing.size === 0 || resolving) return;
  resolving = true;
  for (const id of missing) triedNames.add(id);
  if (events.length === 0) {
    const res = await api.events();
    if (res.status === 200 && Array.isArray(res.body)) events = res.body;
  }
  for (const event of events.slice(0, NAME_LOOKUP_EVENTS)) {
    if (missing.size === 0) break;
    const res = await api.categories(event.id);
    if (res.status !== 200 || !Array.isArray(res.body)) continue;
    for (const category of res.body) {
      remember(category, event);
      missing.delete(category.id);
    }
  }
  resolving = false;
  renderOrders();
}

// My tickets and resale show the date and venue of events the visitor may not have opened yet.
async function ensureEvents() {
  if (events.length) return;
  const res = await api.events();
  if (res.status === 200 && Array.isArray(res.body)) events = res.body;
}

/* Start */

function refresh() {
  if (document.visibilityState !== "visible") return;
  if (route.name === "event" && current) {
    loadCategories();
    showOffers(current.id);
  } else if (route.name === "orders") {
    loadOrders();
  } else if (route.name === "tickets") {
    showTickets();
  }
}

async function start() {
  showSimulatedNotice();
  if (simulated) {
    $("code-pay").removeAttribute("target");
    $("code-pay").querySelector(".sr-only").remove();
    $("code-hint").textContent = "Rebut Pay is a simulated bank page. In a simulated visit it opens in this tab; come back to My orders after paying.";
    $("email").disabled = true;
    $("email-hint").textContent = "No email is sent on this page: nothing here reaches a mail server.";
  }
  buildCards($("cards-box"), "card", "text");
  buildCards($("r-cards"), "resale-card", "resale");
  setUpTickets({
    api: () => api, account: () => account, recheck: recheckSession, say, go, eventById, whenText, venueText,
    ensureEvents,
  });
  account = await session();
  prefillEmail();
  paintGates();
  onSession((me) => {
    account = me;
    if (!me.authenticated && flow) clear();
    if (!me.authenticated) {
      $("email").value = "";
      emailEdited = false;
      forgetTickets();
    }
    prefillEmail();
    paintGates();
    if (route.name === "orders") loadOrders();
    if (route.name === "tickets") showTickets();
    if (route.name === "resale") showResale(route.id);
    if (current) refreshChoose();
  });
  const loaded = await apis();
  api = loaded.store;
  const config = loaded.config || {};
  if (config.maxTicketsPerOrder) max = config.maxTicketsPerOrder;
  followMs = config.followSeconds ? config.followSeconds * 1000 : null;
  $("events-refresh").addEventListener("click", loadEvents);
  $("orders-refresh").addEventListener("click", loadOrders);
  $("search").addEventListener("input", () => {
    filter.query = $("search").value;
    applyFilter(true);
  });
  $("search-form").addEventListener("submit", (event) => {
    event.preventDefault();
    filter.query = $("search").value;
    applyFilter(false);
    $("results-h").setAttribute("tabindex", "-1");
    $("results-h").focus();
  });
  window.addEventListener("hashchange", () => onRoute(true));
  setInterval(refresh, REFRESH_MS);
  onRoute(false);
}

start();

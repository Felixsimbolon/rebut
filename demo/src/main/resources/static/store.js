// The store: events, an event's categories, checkout (waiting room, order, hold, payment) and My orders.
// It talks only to the demo service, or with ?fixture to fixture-store.js. The checkout flow follows the Buy it yourself
// panel in buy.js, which stays as it is for the load test page.
import { $, apis, clock, el, focusLost, newKey, plural, problem, rupiah, showSimulatedNotice, simulated } from "./common.js";

const FINAL = new Set(["CONFIRMED", "PAYMENT_FAILED", "REFUNDED", "SOLD_OUT", "FAILED", "CANCELLED"]);
const HELD_LIKE = new Set(["HELD", "PAYING", "PAYMENT_CHECKING", "CONFIRMING"]);

const EXPLAIN = {
  PENDING: "The order was accepted and Inventory is checking whether the tickets can be held.",
  HELD: "The tickets are held for you and nobody else can buy them until the timer ends. Pick a card and pay before then, or cancel the order.",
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

const CARDS = [
  { id: "ok", name: "Approved", token: "tok_ok",
    text: "The bank approves at once. The order should end CONFIRMED." },
  { id: "decline", name: "Declined", token: "tok_decline",
    text: "The bank refuses. No money moves, the tickets go back on sale and the order ends PAYMENT_FAILED." },
  { id: "slow", name: "Slow bank", token: "tok_slow",
    text: "The bank answers after 5 seconds, longer than the 2 seconds Payment waits. Payment then asks the bank what happened, so the order can sit in PAYMENT_CHECKING before it ends." },
  { id: "no_reply", name: "Bank never answers", token: "tok_no_reply",
    text: "The bank takes the money and never replies. Payment finds out by asking, so the order waits in PAYMENT_CHECKING. If the hold ran out first, the money is refunded." },
];

// The same loose shape and length limit as the demo service and Order, so a typo is caught before the wait in the queue.
const EMAIL_SHAPE = /^[^@\s]+@[^@\s]+\.[^@\s]+$/;
const EMAIL_MAX = 254;
const NAMES_KEY = "rebut-store-names";
// An order list names its categories by id only, so names are looked up in at most this many of the newest events.
const NAME_LOOKUP_EVENTS = 10;
const REFRESH_MS = 3000;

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

/* Names of categories, kept so an order list can say "Floor" and not an id */

const names = new Map();
try {
  for (const [id, value] of JSON.parse(sessionStorage.getItem(NAMES_KEY) || "[]")) names.set(id, value);
} catch (e) {
  // Blocked or broken storage: names are looked up again.
}

function remember(category, eventName) {
  names.set(category.id, { category: category.name, event: eventName });
  try {
    sessionStorage.setItem(NAMES_KEY, JSON.stringify([...names]));
  } catch (e) {
    // Names then last until the page reloads.
  }
}

function labelOf(categoryId) {
  return names.get(categoryId) || { category: "Category " + categoryId.slice(0, 8), event: null };
}

/* Small helpers */

function say(text) {
  $("live").textContent = text;
}

function when(iso) {
  const date = new Date(iso);
  return Number.isNaN(date.getTime()) ? null : date;
}

function badge(status) {
  if (status === "CONFIRMED") return "state pass";
  if (status === "PAYMENT_FAILED" || status === "FAILED") return "state fail";
  return FINAL.has(status) || status === "EXPIRED" ? "state" : "state pending";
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
  clearTimeout(f.timer);
  clearInterval(f.hold);
  clearInterval(f.limit);
  const wake = f.wake;
  f.wake = null;
  if (wake) wake();
}

const alive = (f) => flow === f;
const inProgress = () => flow !== null && flow.step !== "done";

/* Views */

const VIEWS = { events: "view-events", event: "view-event", checkout: "view-checkout", orders: "view-orders" };
const HEADINGS = { events: "events-h", event: "event-h", checkout: "checkout-h", orders: "orders-h" };

function parseRoute() {
  const [name, id] = location.hash.slice(1).split("/");
  if (name === "event" && id) return { name: "event", id };
  if (name === "orders" || name === "checkout") return { name, id: null };
  return { name: "events", id: null };
}

function go(hash) {
  if (location.hash === hash) onRoute(false);
  else location.hash = hash;
}

function onRoute(moved) {
  route = parseRoute();
  for (const [name, id] of Object.entries(VIEWS)) $(id).hidden = name !== route.name;
  const section = route.name === "event" ? "events" : route.name;
  for (const link of document.querySelectorAll(".subnav a")) {
    if (link.id === "nav-" + section) link.setAttribute("aria-current", "page");
    else link.removeAttribute("aria-current");
  }
  if (route.name === "events") loadEvents();
  else if (route.name === "event") openEvent(route.id);
  else if (route.name === "orders") loadOrders();
  else renderFlow();
  if (moved) $(HEADINGS[route.name]).focus();
}

/* Events */

async function loadEvents() {
  const state = $("events-state");
  state.textContent = "Loading the events.";
  const res = await api.events();
  if (res.status === 200 && Array.isArray(res.body)) {
    events = res.body;
    const list = $("event-list");
    list.replaceChildren();
    for (const event of events) {
      const li = el("li", "card");
      const link = el("a");
      link.href = "#event/" + event.id;
      link.append(el("strong", "", event.name));
      const added = when(event.createdAt);
      if (added) link.append(el("span", "meta", "Added " + added.toLocaleString()));
      li.append(link);
      list.append(li);
    }
    state.textContent = events.length === 0
      ? "There are no events yet. Create one on the Manage events page, or start a rush on the Load test page." : "";
  } else {
    state.textContent = "Could not load the events (" + problem(res) + "). Try Refresh.";
  }
}

/* One event: its categories and the choice of tickets */

const categoriesBox = $("categories-box");
const qty = $("qty");

function selected() {
  const checked = categoriesBox.querySelector("input:checked");
  return checked && current ? current.categories.find((c) => c.id === checked.value) : null;
}

function refreshChoose() {
  const category = selected();
  const left = category ? Math.max(0, category.available) : max;
  qty.max = String(Math.max(1, Math.min(max, left)));
  $("qty-hint").textContent = "Up to " + max + " tickets per order." + (category ? " " + left + " left in " + category.name + "." : "");
  const count = Number(qty.value);
  const valid = Number.isInteger(count) && count >= 1;
  $("total-line").textContent = category && valid ? "Total " + rupiah(category.price * count) : "";
  $("go").textContent = valid ? "Buy " + plural(count, "ticket") + (category ? ", " + category.name : "") : "Buy tickets";
  $("go").disabled = !category || inProgress();
}

function buildCategories() {
  const list = current.categories;
  const key = list.map((c) => c.id).join(",");
  if (categoriesBox.dataset.key !== key) {
    const before = selected();
    categoriesBox.dataset.key = key;
    categoriesBox.replaceChildren(categoriesBox.firstElementChild);
    for (const category of list) {
      const label = el("label", "choice");
      const input = el("input");
      input.type = "radio";
      input.name = "category";
      input.value = category.id;
      input.addEventListener("change", refreshChoose);
      label.append(input, el("span", "", category.name), el("span", "note"));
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
    label.lastElementChild.textContent = rupiah(category.price) + ", " + (soldOut ? "sold out" : category.available + " available");
  }
  if (!selected()) {
    const first = list.find((c) => c.available > 0);
    if (first) categoriesBox.querySelector('input[value="' + first.id + '"]').checked = true;
  }
  refreshChoose();
}

async function loadCategories() {
  const id = current.id;
  const res = await api.categories(id);
  if (!current || current.id !== id) return;
  const state = $("event-state");
  if (res.status === 200 && Array.isArray(res.body)) {
    current.categories = res.body;
    for (const category of res.body) remember(category, current.name);
    if (res.body.length === 0) {
      state.textContent = "This event has no categories yet. Add some on the Manage events page.";
      $("choose").hidden = true;
      return;
    }
    state.textContent = inProgress() ? "You have a checkout in progress. Open Checkout to finish it or stop it before buying again." : "";
    $("choose").hidden = false;
    buildCategories();
  } else if (res.status === 404) {
    state.textContent = "This event does not exist any more.";
    $("choose").hidden = true;
  } else if (!current.categories.length) {
    state.textContent = "Could not load the categories (" + problem(res) + "). The page tries again in a moment.";
    $("choose").hidden = true;
  }
}

async function openEvent(id) {
  if (!current || current.id !== id) {
    current = { id, name: "", categories: [] };
    categoriesBox.dataset.key = "";
    $("choose").hidden = true;
    $("event-state").textContent = "Loading the tickets.";
    $("choose-message").textContent = "";
  }
  if (!events.some((e) => e.id === id)) {
    const res = await api.events();
    if (res.status === 200 && Array.isArray(res.body)) events = res.body;
  }
  const found = events.find((e) => e.id === id);
  current.name = found ? found.name : "Event";
  $("event-h").textContent = current.name;
  loadCategories();
}

function setMessage(text, isError) {
  const node = $("choose-message");
  node.textContent = text;
  node.className = isError ? "message error" : "message";
}

$("choose").addEventListener("submit", (event) => {
  event.preventDefault();
  if (inProgress()) return setMessage("You have a checkout in progress. Open Checkout to finish it or stop it first.", true);
  const category = selected();
  const count = Number(qty.value);
  if (!category) return setMessage("Pick a category first.", true);
  if (!Number.isInteger(count) || count < 1 || count > max) return setMessage("Pick between 1 and " + max + " tickets.", true);
  if (count > category.available) return setMessage("Only " + category.available + " left in " + category.name + ".", true);
  const email = $("email").value.trim();
  if (email && (email.length > EMAIL_MAX || !EMAIL_SHAPE.test(email))) {
    return setMessage("That does not look like an email address. Use name@example.com or leave it empty.", true);
  }
  setMessage("", false);
  flow = { step: "queue", key: newKey(), eventId: current.id, eventName: current.name, categoryId: category.id,
    categoryName: category.name, quantity: count, token: "", email: email || null, paying: false,
    paid: false, status: null, skew: 0, placedAt: 0, stopped: false, amount: null, holdEnds: 0, orderId: null };
  $("q-place").textContent = "Joining the line";
  $("q-wait").textContent = "";
  say("Joining the waiting room.");
  go("#checkout");
  journey(flow);
});

qty.addEventListener("input", refreshChoose);

/* Checkout */

function renderFlow() {
  const f = flow;
  const hadFocus = $("view-checkout").contains(document.activeElement);
  $("nav-checkout").hidden = !f;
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
  $("o-status").className = f.step === "placing" ? "state pending" : badge(status);
  let explain = EXPLAIN[status] || "The order is " + status + ".";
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
  if (f.orderId) details.push("order " + f.orderId.slice(0, 8));
  $("o-details").textContent = details.join(", ");

  const payable = f.step === "order" && status === "HELD" && !f.paid;
  $("pay-form").hidden = !payable;
  $("pay-go").disabled = f.paying || f.cancelling;
  for (const input of $("cards-box").querySelectorAll("input")) input.disabled = f.paying || f.cancelling;
  $("o-cancel").hidden = !payable;
  $("o-cancel").disabled = f.paying || f.cancelling;
  const done = f.step === "done";
  $("o-again").hidden = !done;
  $("o-leave").hidden = done;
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
  say("Order " + status + ". " + (EXPLAIN[status] || ""));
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

// True once a token is in hand, or none is needed because the event has no room.
async function queue(f) {
  let joining = true;
  while (alive(f)) {
    const res = joining ? await api.join(f.eventId) : await api.me(f.eventId);
    if (!alive(f)) return false;
    if (res.status === 200 && res.body) {
      const view = res.body;
      $("q-limit").textContent = "";
      if (view.status === "ADMITTED") {
        f.token = view.admissionToken;
        return true;
      }
      if (view.status === "CLOSED") {
        f.token = "";
        return true;
      }
      if (view.status === "SOLD_OUT") {
        finish(f, "SOLD_OUT");
        return false;
      }
      if (view.status === "WAITING") {
        $("q-place").textContent = view.position === 1 ? "Next to be let in" : "Number " + view.position + " in line";
        $("q-wait").textContent = "about " + plural(view.estimatedWaitSeconds, "second") + " (a guess)";
        joining = false;
        await pause(f, Math.max(1, view.pollAfterSeconds || 1) * 1000);
      } else {
        // NOT_IN_QUEUE: the place was dropped, so join again at the back.
        $("q-place").textContent = "Your place was dropped. Joining again at the back.";
        $("q-wait").textContent = "";
        joining = true;
        await pause(f, 500);
      }
    } else if (res.status === 429) {
      await limitedWait(f, res, $("q-limit"));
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
      admissionToken: f.token || undefined, idempotencyKey: f.key, email: f.email || undefined });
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

async function follow(f) {
  while (alive(f)) {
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
      await pause(f, view.status === "HELD" && !f.paid ? 2000 : 1000);
    } else if (res.status === 429) {
      await limitedWait(f, res, $("o-limit"));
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
  const eventId = flow ? flow.eventId : null;
  clear();
  go(eventId ? "#event/" + eventId : "#events");
});

function buildCards() {
  const box = $("cards-box");
  for (const card of CARDS) {
    const label = el("label", "choice");
    const input = el("input");
    input.type = "radio";
    input.name = "card";
    input.value = card.id;
    input.checked = card.id === "ok";
    label.append(input, el("span", "", card.name), el("span", "note", card.token), el("span", "desc", card.text));
    box.append(label);
  }
}

/* My orders */

const idOf = (order) => order.orderId || order.id;

async function loadOrders() {
  const state = $("orders-state");
  const res = await api.orders();
  if (route.name !== "orders") return;
  if (res.status === 200 && Array.isArray(res.body)) {
    rows = res.body;
    renderOrders();
    state.textContent = rows.length === 0 ? "No orders yet. Pick an event on the Events tab." : "";
    lookUpNames();
  } else {
    state.textContent = "Could not load your orders (" + problem(res) + "). Try Refresh.";
  }
}

function renderOrders() {
  const key = rows.map((o) => idOf(o) + ":" + o.status + ":" + (names.has(o.categoryId) ? "n" : "")).join("|")
    + "#" + [...rowMessages].join("|");
  if (key === rowsKey) return;
  rowsKey = key;
  const focused = document.activeElement && document.activeElement.dataset ? document.activeElement.dataset.focusKey : null;
  const list = $("order-list");
  list.replaceChildren();
  for (const order of rows) {
    const id = idOf(order);
    const label = labelOf(order.categoryId);
    const li = el("li", "order");
    const head = el("div", "order-head");
    head.append(el("strong", "", label.category), el("span", badge(order.status), order.status));
    li.append(head);
    const bits = [];
    if (label.event) bits.push(label.event);
    bits.push(plural(order.quantity, "ticket"));
    if (typeof order.amount === "number") bits.push(rupiah(order.amount));
    bits.push("order " + id.slice(0, 8));
    li.append(el("p", "muted", bits.join(", ")));
    const ends = order.status === "HELD" ? when(order.holdExpiresAt) : null;
    li.append(el("p", "", EXPLAIN[order.status] || "The order is " + order.status + "."));
    if (ends) li.append(el("p", "", "The hold ends at " + ends.toLocaleTimeString() + "."));
    const actions = el("div", "row");
    if (!FINAL.has(order.status) && order.status !== "EXPIRED") {
      const open = el("button", "", order.status === "HELD" ? "Pay for this order" : "Follow this order");
      open.type = "button";
      open.dataset.focusKey = "open-" + id;
      open.addEventListener("click", () => openOrder(order));
      actions.append(open);
    }
    if (order.status === "HELD") {
      const cancel = el("button", "danger", "Cancel this order");
      cancel.type = "button";
      cancel.dataset.focusKey = "cancel-" + id;
      cancel.addEventListener("click", () => cancelRow(order, cancel));
      actions.append(cancel);
    }
    if (actions.children.length) li.append(actions);
    const message = el("p", "message", rowMessages.get(id) || "");
    message.setAttribute("role", "status");
    li.append(message);
    list.append(li);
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
    const f = { step: "order", key: null, eventId: null, eventName: label.event, categoryId: order.categoryId,
      categoryName: label.category, quantity: order.quantity, token: "", email: null, paying: false,
      paid: order.status !== "HELD", status: order.status, skew: 0, placedAt: Date.now(), stopped: false, amount: null,
      holdEnds: 0, orderId: id };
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
      remember(category, event.name);
      missing.delete(category.id);
    }
  }
  resolving = false;
  renderOrders();
}

/* Start */

function refresh() {
  if (document.visibilityState !== "visible") return;
  if (route.name === "event" && current) loadCategories();
  else if (route.name === "orders") loadOrders();
}

async function start() {
  showSimulatedNotice();
  if (simulated) {
    $("email").disabled = true;
    $("email-hint").textContent = "No email is sent on this page: nothing here reaches a mail server.";
  }
  buildCards();
  const loaded = await apis();
  api = loaded.store;
  const config = loaded.config || {};
  if (config.maxTicketsPerOrder) max = config.maxTicketsPerOrder;
  followMs = config.followSeconds ? config.followSeconds * 1000 : null;
  $("events-refresh").addEventListener("click", loadEvents);
  $("orders-refresh").addEventListener("click", loadOrders);
  window.addEventListener("hashchange", () => onRoute(true));
  setInterval(refresh, REFRESH_MS);
  onRoute(false);
}

start();

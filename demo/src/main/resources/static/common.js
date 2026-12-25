// Small helpers the store and the admin page share. The rush page has its own copies in buy.js and app.js.
export const $ = (id) => document.getElementById(id);

export const simulated = new URLSearchParams(location.search).has("fixture");

const STORAGE_KEY = "rebut-demo-visitor";
const MONEY = new Intl.NumberFormat("id-ID", { style: "currency", currency: "IDR", maximumFractionDigits: 0 });
const DAY = new Intl.DateTimeFormat("en-GB", { day: "numeric" });
const MONTH = new Intl.DateTimeFormat("en-GB", { month: "short" });
const LONG = new Intl.DateTimeFormat("en-GB", { weekday: "long", day: "numeric", month: "long", year: "numeric" });
const CLOCK = new Intl.DateTimeFormat("en-GB", { hour: "2-digit", minute: "2-digit", hour12: false });

export function visitorId() {
  try {
    const saved = sessionStorage.getItem(STORAGE_KEY);
    if (saved) return saved;
  } catch (e) {
    // Blocked storage: the id then lasts until the page reloads.
  }
  const bytes = new Uint8Array(12);
  crypto.getRandomValues(bytes);
  const id = Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
  try {
    sessionStorage.setItem(STORAGE_KEY, id);
  } catch (e) {
    // Same as above.
  }
  return id;
}

export function newKey() {
  if (crypto.randomUUID) return crypto.randomUUID();
  return visitorId() + "-" + Date.now().toString(36) + Math.random().toString(36).slice(2, 8);
}

export function el(tag, className, value) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (value !== undefined) node.textContent = value;
  return node;
}

export function plural(n, word) {
  return n + " " + word + (n === 1 ? "" : "s");
}

export function clock(ms) {
  const total = Math.max(0, Math.ceil(ms / 1000));
  return Math.floor(total / 60) + ":" + String(total % 60).padStart(2, "0");
}

/** Prices and amounts are whole rupiah, written "Rp 150.000". */
export function rupiah(n) {
  return typeof n === "number" ? MONEY.format(n) : "";
}

/** An ISO instant as a Date, or null: rush events have no date, and a bad value must not break a card. */
export function instant(iso) {
  if (!iso) return null;
  const date = new Date(iso);
  return Number.isNaN(date.getTime()) ? null : date;
}

/** Day, short month, long date and clock time in the viewer's own time zone, or null without a date. */
export function dateParts(iso) {
  const date = instant(iso);
  return date ? { day: DAY.format(date), month: MONTH.format(date), long: LONG.format(date), time: CLOCK.format(date) } : null;
}

/** "14:00", with the day added when it is not today, for the time a sale opens. */
export function opening(iso) {
  const parts = dateParts(iso);
  if (!parts) return "";
  return parts.long === LONG.format(new Date()) ? parts.time : parts.time + " on " + parts.long;
}

/** The value a datetime-local field takes for an instant. */
export function localInput(iso) {
  const date = instant(iso);
  if (!date) return "";
  const pad = (n) => String(n).padStart(2, "0");
  return date.getFullYear() + "-" + pad(date.getMonth() + 1) + "-" + pad(date.getDate()) + "T" + pad(date.getHours()) + ":" + pad(date.getMinutes());
}

/** The instant a datetime-local value means in the viewer's time zone, or null for an empty field. */
export function fromLocalInput(value) {
  if (!value) return null;
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? null : date.toISOString();
}

/** The words of an error answer: the message the services send, or what the status says. */
export function problem(res) {
  const body = res.body;
  if (body && (body.message || body.detail || body.title)) return body.message || body.detail || body.title;
  if (res.status === 0) return "The demo service did not answer.";
  return "The demo answered " + res.status + ".";
}

function cookie(name) {
  for (const part of document.cookie.split("; ")) {
    const at = part.indexOf("=");
    if (part.slice(0, at) === name) return decodeURIComponent(part.slice(at + 1));
  }
  return "";
}

/** The demo service sends the token as a cookie the page may read and wants it back in a header on every change. */
export async function csrfToken() {
  let token = cookie("XSRF-TOKEN");
  if (!token) {
    // A first visit that went straight to a form: any read makes the service hand the cookie out.
    try {
      await fetch("/api/me");
    } catch (e) {
      return "";
    }
    token = cookie("XSRF-TOKEN");
  }
  return token;
}

/** One call to the demo service as {status, body, retryAfter}. A network failure is status 0, never a throw. */
export async function call(method, path, body, headers) {
  try {
    const sent = { ...headers };
    if (method !== "GET") sent["X-XSRF-TOKEN"] = await csrfToken();
    if (body !== undefined) sent["Content-Type"] = "application/json";
    const response = await fetch(path, { method, headers: sent, body: body === undefined ? undefined : JSON.stringify(body) });
    let json = null;
    try {
      json = await response.json();
    } catch (e) {
      json = null;
    }
    const wait = response.headers.get("Retry-After");
    return { status: response.status, body: json, retryAfter: wait === null || wait === "" ? null : Number(wait) };
  } catch (e) {
    return { status: 0, body: null, retryAfter: null };
  }
}

/** The store's calls to the demo service. The fixture module offers the same methods. Reading is open; the rest needs the login. */
export function storeApi(id) {
  const h = { "X-Visitor-Id": id };
  const send = (method, path, body) => call(method, "/api/store" + path, body, h);
  return {
    events: () => send("GET", "/events"),
    event: (eventId) => send("GET", "/events/" + eventId),
    categories: (eventId) => send("GET", "/events/" + eventId + "/categories"),
    seats: (eventId, categoryId) => send("GET", "/events/" + eventId + "/categories/" + categoryId + "/seats"),
    join: (eventId) => send("POST", "/events/" + eventId + "/queue"),
    me: (eventId) => send("GET", "/events/" + eventId + "/queue"),
    draw: (eventId) => send("GET", "/events/" + eventId + "/queue/draw"),
    order: (eventId, body) => send("POST", "/events/" + eventId + "/orders", body),
    orders: () => send("GET", "/orders"),
    get: (orderId) => send("GET", "/orders/" + orderId),
    // The fixture module has no streams, so a simulated visit keeps polling.
    queueStream: (eventId) => new EventSource("/api/store/events/" + eventId + "/queue/stream"),
    orderStream: (orderId) => new EventSource("/api/store/orders/" + orderId + "/stream"),
    pay: (orderId, card) => send("POST", "/orders/" + orderId + "/pay", { card }),
    cancel: (orderId) => send("POST", "/orders/" + orderId + "/cancel"),
    tickets: () => send("GET", "/tickets"),
    transfer: (ticketId) => send("POST", "/tickets/" + ticketId + "/transfer"),
    cancelTransfer: (ticketId) => send("POST", "/tickets/" + ticketId + "/transfer/cancel"),
    claim: (code) => send("POST", "/tickets/claim", { code }),
    list: (ticketId, price) => send("POST", "/tickets/" + ticketId + "/listing", { price }),
    cancelListing: (ticketId) => send("POST", "/tickets/" + ticketId + "/listing/cancel"),
    listings: (eventId) => send("GET", "/events/" + eventId + "/listings"),
    reserve: (listingId, idempotencyKey) => send("POST", "/listings/" + listingId + "/reserve", { idempotencyKey }),
    resales: () => send("GET", "/resales"),
    resale: (resaleId) => send("GET", "/resales/" + resaleId),
    payResale: (resaleId, card) => send("POST", "/resales/" + resaleId + "/pay", { card }),
  };
}

/** The admin page's calls to the demo service. The fixture module offers the same methods. */
export function adminApi(id) {
  const h = { "X-Visitor-Id": id };
  const send = (method, path, body) => call(method, "/api/admin" + path, body, h);
  return {
    events: () => send("GET", "/events"),
    categories: (eventId) => send("GET", "/events/" + eventId + "/categories"),
    summary: (eventId) => send("GET", "/events/" + eventId + "/summary"),
    event: (eventId) => send("GET", "/events/" + eventId),
    createEvent: (body) => send("POST", "/events", body),
    updateEvent: (eventId, body) => send("PATCH", "/events/" + eventId, body),
    deleteEvent: (eventId) => send("DELETE", "/events/" + eventId),
    createCategory: (eventId, body) => send("POST", "/events/" + eventId + "/categories", body),
    updateCategory: (categoryId, body) => send("PATCH", "/categories/" + categoryId, body),
    deleteCategory: (categoryId) => send("DELETE", "/categories/" + categoryId),
    room: (eventId) => send("GET", "/events/" + eventId + "/room"),
    setRoom: (eventId, body) => send("PUT", "/events/" + eventId + "/room", body),
  };
}

/** Rebut Pay's calls: look a payment code up and pay it. The key belongs to one click and is sent again on a retry of it. */
export function payApi(id) {
  const h = { "X-Visitor-Id": id };
  return {
    look: (code) => call("GET", "/api/pay/" + encodeURIComponent(code), undefined, h),
    pay: (code, card, key) => call("POST", "/api/pay/" + encodeURIComponent(code), { card }, { ...h, "Idempotency-Key": key }),
  };
}

/** The fixture module is loaded only when it is needed, so a normal visit never downloads it. */
export async function apis() {
  const id = visitorId();
  if (simulated) {
    const fixture = await import("./fixture-store.js");
    return { store: fixture.storeApi(), admin: fixture.adminApi(), pay: fixture.payApi(), config: fixture.config };
  }
  const config = await call("GET", "/api/config");
  return { store: storeApi(id), admin: adminApi(id), pay: payApi(id), config: config.body };
}

/** "1234567890123456" as "1234 5678 9012 3456", the way a bank shows a virtual account number. */
export function groupCode(code) {
  return typeof code === "string" ? code.replace(/(\d{4})(?=\d)/g, "$1 ") : "";
}

/** Says on the page, once, that nothing on it is real. */
export function showSimulatedNotice() {
  const note = $("sim-note");
  if (note) note.hidden = !simulated;
}

/** Hiding or disabling the focused control drops focus to <body>, so the next Tab starts at the top again. */
export function focusLost() {
  const now = document.activeElement;
  return !now || now === document.body || now.disabled === true || now.closest("[hidden]") !== null;
}

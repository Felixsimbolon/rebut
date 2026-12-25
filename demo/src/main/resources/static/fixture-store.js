// Development and static hosting only (?fixture): the store and the Manage events page answered by the browser itself,
// with no backend. The events, prices, queue and payments are made up here. The state lives in sessionStorage so an
// event created on the admin page shows up in the store of the same tab. Every number here is invented for the page.
// The accounts, the admin role and the payment codes are simulated here too: nothing is sent anywhere and no password
// is kept readable, but this is a demo of the screens, not of security.
import { HOLD_MS, PENDING_MS, statusOf } from "./fixture.js";

const KEY = "rebut-fixture-store";
const LATENCY_MS = 150;
const QUEUE_STEPS = 3;
const MAX_TICKETS = 4;
const MAX_RATE = 100;
// The hold, the margin and two minutes, like the demo service's own follow limit.
const FOLLOW_SECONDS = HOLD_MS / 1000 + 15 + 120;
const HELD_LIKE = ["HELD", "PAYING", "PAYMENT_CHECKING", "CONFIRMING"];

/** The admin of a simulated visit, documented in the README. It is not a secret: nothing real is behind it. */
export const FIXTURE_ADMIN = { username: "admin", password: "admin-local-pw" };
const ACCOUNTS_KEY = "rebut-fixture-accounts";
const SESSION_KEY = "rebut-fixture-session";
const USERNAME = /^[a-z0-9_.-]{3,32}$/;
const EMAIL = /^[^@\s]+@[^@\s]+\.[^@\s]+$/;

export const config = {
  defaults: { admitRate: 20 },
  limits: { admitRate: MAX_RATE },
  maxTicketsPerOrder: MAX_TICKETS,
  followSeconds: FOLLOW_SECONDS,
};

function uuid() {
  if (crypto.randomUUID) return crypto.randomUUID();
  const hex = (n) => Array.from({ length: n }, () => Math.floor(Math.random() * 16).toString(16)).join("");
  return hex(8) + "-" + hex(4) + "-4" + hex(3) + "-8" + hex(3) + "-" + hex(12);
}

// Every name, venue and city below is invented for the simulated view; none is a real act or a real venue.
function seed() {
  const now = Date.now();
  const at = (days, hour, minute) => {
    const date = new Date(now);
    date.setDate(date.getDate() + days);
    date.setHours(hour, minute, 0, 0);
    return date.toISOString();
  };
  const event = (name, ago, details, categories, room) => ({
    id: uuid(), name, createdAt: new Date(now - ago).toISOString(), room, ...details,
    categories: categories.map(([n, total, price]) => ({ id: uuid(), name: n, total, price })),
  });
  // A category with numbered seats, a few of them already sold so the map shows both states.
  const seated = (name, price, rows, seatsPerRow, sold) =>
    ({ id: uuid(), name, total: rows * seatsPerRow, price, layout: { rows, seatsPerRow, section: "" }, sold });
  const lantern = event("Paper Lantern Theatre", 21600000,
    { venue: "Pendopo Arum Theatre", city: "Semarang", startsAt: at(9, 19, 0),
      description: "Simulated event. An invented shadow play in a small hall. The stalls have numbered seats, so you choose where you sit." },
    [["Back benches", 40, 60000]], null);
  lantern.categories.unshift(seated("Numbered stalls", 140000, 6, 12, ["A5", "A6", "A7", "A8", "B6", "B7", "C1", "C2"]));
  return {
    events: [
      event("Sunrise Valley Festival", 3600000,
        { venue: "Padang Lembayung Grounds", city: "Yogyakarta", startsAt: at(21, 15, 0),
          description: "Simulated event. A full day of invented bands on one open field, with food stalls and a quiet corner. This event has a waiting room, so buying starts in a line." },
        [["General", 30, 60000]], { rate: 10 }),
      event("Orchestra of the Seven Hills", 7200000,
        { venue: "Balai Nada Concert Hall", city: "Jakarta", startsAt: at(12, 19, 30),
          description: "Simulated event. An invented chamber orchestra plays an evening of short pieces. Doors open one hour before the music." },
        [["Stalls", 80, 350000], ["Circle", 60, 225000], ["Gallery", 40, 120000]], null),
      event("Late Shift Comedy Night", 10800000,
        { venue: "Gudang Tawa Theatre", city: "Bandung", startsAt: at(6, 20, 0),
          description: "Simulated event. Five invented comics, one stage, about two hours with a short break." },
        [["Front row", 12, 175000], ["Standard", 50, 95000]], null),
      event("Harbour Lights Open Air", 14400000,
        { venue: "Dermaga Timur Field", city: "Surabaya", startsAt: at(34, 18, 0),
          description: "Simulated event. An evening by the water with invented bands and a lantern walk at the end." },
        [["Standing", 100, 85000], ["VIP deck", 20, 450000]], null),
      event("Rooftop Short Films", 18000000,
        { venue: "Atap Bintang Terrace", city: "Bandung", startsAt: at(3, 19, 15),
          description: "Simulated event. Six invented short films under the sky. Only four beanbag seats, so it sells out fast." },
        [["Beanbag seat", 4, 55000]], null),
      lantern,
    ],
    orders: [],
  };
}

const textOrNull = (value, limit) => (typeof value === "string" && value.trim() !== "" ? value.trim().slice(0, limit) : null);

function eventView(event) {
  return {
    id: event.id, name: event.name, createdAt: event.createdAt, venue: event.venue || null, city: event.city || null,
    startsAt: event.startsAt || null, description: event.description || null,
  };
}

// An ISO instant or nothing: a value that is not a date is refused like the real service refuses it.
function validInstant(value) {
  return value === null || value === undefined || (typeof value === "string" && !Number.isNaN(Date.parse(value)));
}

function load() {
  try {
    const saved = sessionStorage.getItem(KEY);
    if (saved) return JSON.parse(saved);
  } catch (e) {
    // Blocked or broken storage: the page starts from the sample data and keeps changes in memory.
  }
  return null;
}

const state = load() || seed();
if (!state.tickets) seedTickets();
const places = new Map();

function save() {
  try {
    sessionStorage.setItem(KEY, JSON.stringify(state));
  } catch (e) {
    // The state then lasts until the page reloads.
  }
}

const reply = (status, body = null, retryAfter = null) =>
  new Promise((resolve) => setTimeout(() => resolve({ status, body, retryAfter }), LATENCY_MS));

const inLobby = (room) => Boolean(room.opensAt) && Date.now() < Date.parse(room.opensAt);

const toHex = (bytes) => Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
const sha256 = async (text) => toHex(new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text))));

// The same shuffle as the gateway's (xorshift128 and Fisher-Yates over the sorted hashes), so a simulated draw checks out.
function drawOrder(hashes, seed) {
  const list = [...hashes].sort();
  let [x, y, z, w] = [0, 8, 16, 24].map((at) => parseInt(seed.slice(at, at + 8), 16) | 0);
  for (let i = list.length; i > 1; i--) {
    const t = x ^ (x << 11);
    x = y;
    y = z;
    z = w;
    w = w ^ (w >>> 19) ^ t ^ (t >>> 8);
    const j = (w >>> 0) % i;
    [list[i - 1], list[j]] = [list[j], list[i - 1]];
  }
  return list;
}

// What every answer of a drawn room carries.
const drawFields = (room) => room.opensAt && !inLobby(room)
  ? { drawCommitment: room.drawCommitment, drawSeed: room.seed, lobbySize: room.lobby.length, drawnAt: room.opensAt }
  : {};

function lobbyReply(room) {
  const wait = Math.ceil((Date.parse(room.opensAt) - Date.now()) / 1000);
  return reply(200, { status: "LOBBY", opensAt: room.opensAt, pollAfterSeconds: Math.max(1, Math.min(5, wait)),
    drawCommitment: room.drawCommitment });
}

// Simulated: one check per five seconds, judging this file's own made-up latency against the room's target.
function simulateAdaptive(room) {
  const limits = room.adaptive;
  if (!limits || Date.now() - (limits.checkedAt || 0) < 5000) return;
  limits.checkedAt = Date.now();
  limits.judged = true;
  const next = LATENCY_MS > limits.targetP95Ms
    ? Math.max(limits.minRate, Math.floor(room.rate / 2))
    : Math.min(limits.maxRate, room.rate + 2);
  if (next !== room.rate) {
    limits.lastDirection = next > room.rate ? "UP" : "DOWN";
    limits.lastAdjustedAt = new Date().toISOString();
    room.rate = next;
  }
  save();
}

function roomView(room) {
  simulateAdaptive(room);
  const view = { open: true, mode: room.adaptive ? "ADAPTIVE" : "FIXED", rate: room.rate };
  if (room.adaptive) {
    const { minRate, maxRate, targetP95Ms, lastDirection, lastAdjustedAt, judged } = room.adaptive;
    Object.assign(view, { minRate, maxRate, targetP95Ms });
    if (judged) Object.assign(view, { lastP95Ms: LATENCY_MS, lastErrorShare: 0 });
    if (lastAdjustedAt) Object.assign(view, { lastDirection, lastAdjustedAt });
  }
  if (room.opensAt) {
    view.opensAt = room.opensAt;
    view.drawn = !inLobby(room);
    view.lobby = view.drawn ? 0 : room.lobby.length;
    if (view.drawn) view.lobbySize = room.lobby.length;
  }
  return view;
}

function statusNow(order) {
  if (order.refused) return Date.now() < order.at + PENDING_MS ? "PENDING" : "FAILED";
  return order.cancelledAt ? "CANCELLED" : statusOf(order, Date.now());
}

/* Numbered seats, laid out and ranked like Inventory's: row A is nearest the stage, and in a row the middle is best. */

const rowLabel = (r) => (r <= 26 ? String.fromCharCode(64 + r)
  : String.fromCharCode(64 + Math.floor((r - 1) / 26), 65 + ((r - 1) % 26)));

/** Every seat of a reserved category with its state now, in map order. */
function seatsOf(category) {
  const { rows, seatsPerRow, section } = category.layout;
  const taken = new Map((category.sold || []).map((label) => [label, "SOLD"]));
  for (const order of state.orders) {
    if (order.categoryId !== category.id || order.refused) continue;
    const status = statusNow(order);
    const seat = status === "CONFIRMED" ? "SOLD" : status === "PENDING" || HELD_LIKE.includes(status) ? "HELD" : null;
    if (seat) for (const label of order.seats) taken.set(label, seat);
  }
  const list = [];
  for (let r = 1; r <= rows; r++) {
    for (let number = 1; number <= seatsPerRow && list.length < category.total; number++) {
      const row = rowLabel(r);
      const label = (section ? section + " " : "") + row + number;
      list.push({ id: category.id + ":" + r + "-" + number, section, row, number, label, status: taken.get(label) || "AVAILABLE",
        rank: r * 10000 + Math.abs(2 * number - (seatsPerRow + 1)) });
    }
  }
  return list;
}

/** The best free seats: the best run of neighbours in one row when together, else the best ones anywhere. Null when none fit. */
function bestSeats(category, quantity, together) {
  const free = seatsOf(category).filter((s) => s.status === "AVAILABLE");
  const score = (run) => run.reduce((sum, s) => sum + s.rank, 0);
  if (!together) return free.sort((a, b) => a.rank - b.rank).slice(0, quantity);
  let best = null;
  for (let at = 0; at + quantity <= free.length; at++) {
    const run = free.slice(at, at + quantity);
    const inOneRow = run.every((s, i) => s.row === run[0].row && s.number === run[0].number + i);
    if (inOneRow && (!best || score(run) < score(best))) best = run;
  }
  return best;
}

function counts(category) {
  if (category.layout) {
    const seats = seatsOf(category);
    const count = (status) => seats.filter((s) => s.status === status).length;
    return { held: count("HELD"), sold: count("SOLD"), available: count("AVAILABLE") };
  }
  let held = 0;
  let sold = 0;
  for (const order of state.orders) {
    if (order.categoryId !== category.id) continue;
    const status = statusNow(order);
    if (status === "CONFIRMED") sold += order.quantity;
    else if (HELD_LIKE.includes(status)) held += order.quantity;
  }
  return { held, sold, available: category.total - held - sold };
}

function findEvent(id) {
  return state.events.find((e) => e.id === id);
}

function findCategory(id) {
  for (const event of state.events) {
    const category = event.categories.find((c) => c.id === id);
    if (category) return { event, category };
  }
  return null;
}

function categoryView(category) {
  return { id: category.id, name: category.name, total: category.total, available: counts(category).available, price: category.price,
    kind: category.layout ? "RESERVED" : "GENERAL" };
}

function hasOrders(categoryId) {
  return state.orders.some((o) => o.categoryId === categoryId);
}

function orderView(order) {
  const found = findCategory(order.categoryId);
  const deadline = new Date(order.at + PENDING_MS + HOLD_MS).toISOString();
  const held = statusNow(order) !== "PENDING" && !order.refused;
  return {
    orderId: order.id, status: statusNow(order), categoryId: order.categoryId, quantity: order.quantity,
    seats: held && order.seats ? order.seats : [],
    holdExpiresAt: deadline, failureReason: statusNow(order) === "FAILED" ? order.refused : null,
    paymentCode: held && order.code ? order.code : null,
    paymentExpiresAt: held && order.code ? deadline : null,
    amount: found ? found.category.price * order.quantity : null, createdAt: new Date(order.at).toISOString(), serverTime: Date.now(),
  };
}

// 16 random digits that no other simulated order has, like the real code.
function newCode() {
  let code;
  do {
    code = Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) => String(b % 10)).join("");
  } while (state.orders.some((o) => o.code === code));
  return code;
}

/* Tickets, transfer and resale, following Order's rules: one ticket per unit of a confirmed order, a claim code that
   is kept only as a hash, a price cap, and a seller paid after the buyer has the ticket */

const CLAIM_MS = 24 * 60 * 60 * 1000;
const CAP_PERCENT = 100;
const CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

/** One offer from a made-up seller, so an event page has something on resale before the visitor sells anything. */
function seedTickets() {
  state.tickets = [];
  state.listings = [];
  state.resales = [];
  const event = state.events.find((e) => e.name === "Orchestra of the Seven Hills");
  if (!event) return;
  const category = event.categories[0];
  const ticket = { id: uuid(), orderId: uuid(), eventId: event.id, categoryId: category.id, seat: null,
    faceValue: category.price, owner: "simulated seller", codeHash: null, claimExpiresAt: 0 };
  state.tickets.push(ticket);
  state.listings.push({ id: uuid(), ticketId: ticket.id, price: Math.round(category.price * 0.9), status: "LISTED" });
}

function resaleStatus(resale, now) {
  if (!resale.paid) return now - resale.at < HOLD_MS ? "RESERVED" : "EXPIRED";
  const since = now - resale.paid.at;
  switch (resale.paid.card) {
    case "ok":
      return since < 1000 ? "PAYING" : since < 2500 ? "PAYOUT_PENDING" : "COMPLETED";
    case "decline":
      return since < 1000 ? "PAYING" : "PAYMENT_FAILED";
    case "slow":
      return since < 1500 ? "PAYING" : since < 6000 ? "PAYMENT_CHECKING" : since < 7500 ? "PAYOUT_PENDING" : "COMPLETED";
    default:
      return since < 1500 ? "PAYING" : since < 5000 ? "PAYMENT_CHECKING" : since < 7000 ? "PAYOUT_PENDING" : "COMPLETED";
  }
}

const listingOf = (ticketId) => state.listings.find((l) => l.ticketId === ticketId && l.status === "LISTED");
const reservedNow = (listingId) => state.resales.some((r) => r.listingId === listingId
  && ["RESERVED", "PAYING", "PAYMENT_CHECKING"].includes(resaleStatus(r, Date.now())));

/** Brings the tickets up to date with the clock: issues those of confirmed orders and moves the ones that were paid for. */
function settle() {
  let changed = false;
  for (const order of state.orders) {
    if (order.issued || statusNow(order) !== "CONFIRMED") continue;
    const found = findCategory(order.categoryId);
    if (!found) continue;
    order.issued = true;
    changed = true;
    for (let unit = 0; unit < order.quantity; unit++) {
      state.tickets.unshift({ id: uuid(), orderId: order.id, eventId: found.event.id, categoryId: order.categoryId,
        seat: order.seats ? order.seats[unit] || null : null, faceValue: found.category.price, owner: order.owner,
        codeHash: null, claimExpiresAt: 0 });
    }
  }
  for (const resale of state.resales) {
    if (resale.moved || !["PAYOUT_PENDING", "COMPLETED"].includes(resaleStatus(resale, Date.now()))) continue;
    const listing = state.listings.find((l) => l.id === resale.listingId);
    const ticket = state.tickets.find((t) => t.id === listing.ticketId);
    listing.status = "SOLD";
    ticket.owner = resale.buyer;
    resale.moved = true;
    changed = true;
  }
  if (changed) save();
}

const waitingClaim = (ticket) => Boolean(ticket.codeHash) && Date.now() < ticket.claimExpiresAt;
const ticketStatus = (ticket) => (listingOf(ticket.id) ? "LISTED" : waitingClaim(ticket) ? "TRANSFER_PENDING" : "ACTIVE");

function ticketView(ticket) {
  const listing = listingOf(ticket.id);
  return {
    ticketId: ticket.id, orderId: ticket.orderId, eventId: ticket.eventId, categoryId: ticket.categoryId,
    seat: ticket.seat, faceValue: ticket.faceValue, status: ticketStatus(ticket),
    claimExpiresAt: waitingClaim(ticket) ? new Date(ticket.claimExpiresAt).toISOString() : null,
    maxResalePrice: Math.floor((ticket.faceValue * CAP_PERCENT) / 100),
    listing: listing ? { listingId: listing.id, price: listing.price, reserved: reservedNow(listing.id) } : null,
  };
}

function resaleView(resale) {
  const listing = state.listings.find((l) => l.id === resale.listingId);
  const ticket = state.tickets.find((t) => t.id === listing.ticketId);
  return {
    resaleId: resale.id, listingId: resale.listingId, status: resaleStatus(resale, Date.now()), amount: resale.amount,
    reservedUntil: new Date(resale.at + HOLD_MS).toISOString(), eventId: ticket.eventId, categoryId: ticket.categoryId,
    seat: ticket.seat, serverTime: Date.now(),
  };
}

// A claim code in the shape of Order's, and the form it is hashed in.
const newClaimCode = () => Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) => CODE_ALPHABET[b % CODE_ALPHABET.length])
  .join("").replace(/(.{4})(?=.)/g, "$1-");
const normalized = (code) => String(code).toUpperCase().replace(/[^A-Z0-9]/g, "");

/** Runs a call of the logged-in account on a ticket it owns, after bringing the tickets up to date. */
function withTicket(ticketId, call) {
  const me = who();
  if (!me) return noLogin();
  settle();
  const ticket = state.tickets.find((t) => t.id === ticketId && t.owner === me.username);
  return ticket ? call(ticket) : reply(404, { detail: "Ticket not found" });
}

function busy(ticket) {
  const status = ticketStatus(ticket);
  if (status === "LISTED") return reply(409, { detail: "This ticket is listed for resale; cancel the listing first" });
  if (status === "TRANSFER_PENDING") return reply(409, { detail: "This ticket has a transfer waiting to be claimed; cancel it first" });
  return null;
}

function ticketApi() {
  return {
    tickets() {
      const me = who();
      if (!me) return noLogin();
      settle();
      return reply(200, state.tickets.filter((t) => t.owner === me.username).map(ticketView));
    },
    transfer: (ticketId) => withTicket(ticketId, async (ticket) => {
      if (busy(ticket)) return busy(ticket);
      const code = newClaimCode();
      ticket.codeHash = await sha256(normalized(code));
      ticket.claimExpiresAt = Date.now() + CLAIM_MS;
      save();
      return reply(201, { ticketId, claimCode: code, claimExpiresAt: new Date(ticket.claimExpiresAt).toISOString() });
    }),
    cancelTransfer: (ticketId) => withTicket(ticketId, (ticket) => {
      if (!waitingClaim(ticket)) return reply(409, { detail: "This ticket has no transfer waiting" });
      ticket.codeHash = null;
      save();
      return reply(200, ticketView(ticket));
    }),
    async claim(code) {
      const me = who();
      if (!me) return noLogin();
      const hash = await sha256(normalized(code));
      settle();
      const ticket = state.tickets.find((t) => t.codeHash === hash && waitingClaim(t));
      if (!ticket) return reply(404, { detail: "This claim code does not work: it was used, cancelled or has expired" });
      if (ticket.owner === me.username) return reply(409, { detail: "This ticket is already yours; send the code to the person it is for" });
      ticket.owner = me.username;
      ticket.codeHash = null;
      save();
      return reply(200, ticketView(ticket));
    },
    list: (ticketId, price) => withTicket(ticketId, (ticket) => {
      if (busy(ticket)) return busy(ticket);
      const most = ticketView(ticket).maxResalePrice;
      if (!whole(price)) return reply(400, { message: "The price must be a whole number above zero." });
      if (price > most) return reply(422, { detail: "The price can be at most " + most + " (" + CAP_PERCENT + "% of the face value)" });
      state.listings.push({ id: uuid(), ticketId, price, status: "LISTED" });
      save();
      return reply(201, ticketView(ticket));
    }),
    cancelListing: (ticketId) => withTicket(ticketId, (ticket) => {
      const listing = listingOf(ticketId);
      if (!listing) return reply(409, { detail: "This ticket is not listed" });
      if (reservedNow(listing.id)) return reply(409, { detail: "A buyer is paying for this ticket right now" });
      listing.status = "CANCELLED";
      save();
      return reply(200, ticketView(ticket));
    }),
    listings(eventId) {
      settle();
      const offers = [];
      for (const listing of state.listings) {
        if (listing.status !== "LISTED" || reservedNow(listing.id)) continue;
        const ticket = state.tickets.find((t) => t.id === listing.ticketId);
        if (ticket.eventId !== eventId) continue;
        offers.push({ listingId: listing.id, categoryId: ticket.categoryId, seat: ticket.seat, price: listing.price,
          faceValue: ticket.faceValue });
      }
      return reply(200, offers);
    },
    reserve(listingId, key) {
      const me = who();
      if (!me) return noLogin();
      settle();
      const known = state.resales.find((r) => r.key === key && r.buyer === me.username);
      if (known) return reply(200, resaleView(known));
      const listing = state.listings.find((l) => l.id === listingId);
      if (!listing) return reply(404, { detail: "Listing not found" });
      const ticket = state.tickets.find((t) => t.id === listing.ticketId);
      if (ticket.owner === me.username) return reply(409, { detail: "You cannot buy your own listing" });
      if (listing.status !== "LISTED" || reservedNow(listingId)) return reply(409, { detail: "This ticket is not on sale any more" });
      const resale = { id: uuid(), listingId, buyer: me.username, key, amount: listing.price, at: Date.now(), paid: null };
      state.resales.unshift(resale);
      save();
      return reply(201, resaleView(resale));
    },
    resales() {
      const me = who();
      if (!me) return noLogin();
      settle();
      return reply(200, state.resales.filter((r) => r.buyer === me.username).map(resaleView));
    },
    resale(resaleId) {
      const me = who();
      if (!me) return noLogin();
      settle();
      const resale = state.resales.find((r) => r.id === resaleId && r.buyer === me.username);
      return resale ? reply(200, resaleView(resale)) : reply(404, { detail: "Resale not found" });
    },
    payResale(resaleId, card) {
      const me = who();
      if (!me) return noLogin();
      const resale = state.resales.find((r) => r.id === resaleId && r.buyer === me.username);
      if (!resale) return reply(404, { detail: "Resale not found" });
      if (resale.paid || resaleStatus(resale, Date.now()) !== "RESERVED") {
        return reply(409, { detail: "This purchase cannot be paid now." });
      }
      resale.paid = { card, at: Date.now() };
      save();
      return reply(202, resaleView(resale));
    },
  };
}

/* Accounts: kept in this browser, the session in this tab */

let memoryAccounts = {};

function readAccounts() {
  try {
    return JSON.parse(localStorage.getItem(ACCOUNTS_KEY) || "{}");
  } catch (e) {
    return memoryAccounts;
  }
}

function writeAccounts(accounts) {
  memoryAccounts = accounts;
  try {
    localStorage.setItem(ACCOUNTS_KEY, JSON.stringify(accounts));
  } catch (e) {
    // Blocked storage: the accounts then last until the page reloads.
  }
}

let memorySession = null;

function who() {
  try {
    const saved = sessionStorage.getItem(SESSION_KEY);
    return saved ? JSON.parse(saved) : memorySession;
  } catch (e) {
    return memorySession;
  }
}

function setSession(me) {
  memorySession = me;
  try {
    if (me) sessionStorage.setItem(SESSION_KEY, JSON.stringify(me));
    else sessionStorage.removeItem(SESSION_KEY);
  } catch (e) {
    // The session then lasts until the page reloads.
  }
}

async function digest(username, password) {
  const bytes = new TextEncoder().encode("rebut-fixture:" + username + ":" + password);
  const hash = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(hash), (b) => b.toString(16).padStart(2, "0")).join("");
}

const view = (me) => ({ authenticated: true, username: me.username, email: me.email || null, role: me.role });

export function accountApi() {
  return {
    me: () => reply(200, who() ? view(who()) : { authenticated: false }),
    async signUp(body) {
      const username = String(body.username || "").trim().toLowerCase();
      const password = String(body.password || "");
      const email = String(body.email || "").trim();
      if (!USERNAME.test(username)) return reply(400, { message: "The username needs 3 to 32 characters: letters, digits, dot, dash or underscore." });
      if (password.length < 8) return reply(400, { message: "The password needs at least 8 characters." });
      if (email && !EMAIL.test(email)) return reply(400, { message: "That does not look like an email address. Use name@example.com or leave it empty." });
      const accounts = readAccounts();
      if (accounts[username] || username === FIXTURE_ADMIN.username) return reply(409, { message: "That username is taken. Pick another." });
      accounts[username] = { hash: await digest(username, password), email: email || null, role: "USER" };
      writeAccounts(accounts);
      const me = { username, email: email || null, role: "USER" };
      setSession(me);
      return reply(201, view(me));
    },
    async logIn(body) {
      const username = String(body.username || "").trim().toLowerCase();
      const password = String(body.password || "");
      const wrong = () => reply(401, { message: "Wrong username or password." });
      if (username === FIXTURE_ADMIN.username) {
        if (password !== FIXTURE_ADMIN.password) return wrong();
        const me = { username, email: null, role: "ADMIN" };
        setSession(me);
        return reply(200, view(me));
      }
      const known = readAccounts()[username];
      if (!known || known.hash !== (await digest(username, password))) return wrong();
      const me = { username, email: known.email, role: known.role };
      setSession(me);
      return reply(200, view(me));
    },
    logOut() {
      setSession(null);
      return reply(204);
    },
  };
}

const noLogin = () => reply(401, { message: "Log in to do this." });

/** The logged-in order, or null when it is somebody else's: the real gateway answers 404 for those. */
function ownOrder(orderId) {
  const me = who();
  return me ? state.orders.find((o) => o.id === orderId && o.owner === me.username) : null;
}

const named = (name) => typeof name === "string" && name.trim() !== "";
const whole = (n) => Number.isInteger(n) && n >= 1;

export function storeApi() {
  return {
    ...ticketApi(),
    events: () => reply(200, state.events.map(eventView)),
    event(eventId) {
      const event = findEvent(eventId);
      return event ? reply(200, eventView(event)) : reply(404, { detail: "No such event" });
    },
    categories(eventId) {
      const event = findEvent(eventId);
      return event ? reply(200, event.categories.map(categoryView)) : reply(404, { detail: "No such event" });
    },
    seats(eventId, categoryId) {
      const category = findEvent(eventId)?.categories.find((c) => c.id === categoryId);
      if (!category || !category.layout) return reply(404, { detail: "No seat map here" });
      return reply(200, seatsOf(category).map(({ rank, ...seat }) => seat));
    },
    async join(eventId) {
      if (!who()) return noLogin();
      const event = findEvent(eventId);
      if (!event) return reply(404, { detail: "No such event" });
      if (!event.room) return reply(200, { status: "CLOSED" });
      if (inLobby(event.room)) {
        const me = await sha256(who().username);
        if (!event.room.lobby.includes(me)) event.room.lobby.push(me);
        save();
        places.set(eventId, "lobby");
        return lobbyReply(event.room);
      }
      places.set(eventId, QUEUE_STEPS);
      return reply(200, { status: "WAITING", position: QUEUE_STEPS, estimatedWaitSeconds: 2, pollAfterSeconds: 1,
        ...drawFields(event.room) });
    },
    me(eventId) {
      if (!who()) return noLogin();
      let place = places.get(eventId);
      if (place === undefined) return reply(200, { status: "NOT_IN_QUEUE" });
      if (place === "lobby") {
        const event = findEvent(eventId);
        if (event && event.room && inLobby(event.room)) return lobbyReply(event.room);
        place = QUEUE_STEPS + 1;
      }
      place -= 1;
      places.set(eventId, place);
      const drawn = drawFields(findEvent(eventId)?.room || {});
      if (place > 0) return reply(200, { status: "WAITING", position: place, estimatedWaitSeconds: 1, pollAfterSeconds: 1, ...drawn });
      return reply(200, { status: "ADMITTED", admissionToken: "fixture-token", ...drawn });
    },
    async draw(eventId) {
      const room = findEvent(eventId)?.room;
      if (!room || !room.opensAt) return reply(404, { detail: "This event has no lottery" });
      if (inLobby(room)) return reply(200, { drawn: false, opensAt: room.opensAt, drawCommitment: room.drawCommitment });
      const own = who() ? await sha256(who().username) : "";
      return reply(200, { drawn: true, opensAt: room.opensAt, ...drawFields(room),
        lobby: drawOrder(room.lobby, room.seed).map((buyerHash) => ({ buyerHash, you: buyerHash === own })) });
    },
    order(eventId, body) {
      if (!who()) return noLogin();
      const event = findEvent(eventId);
      if (!event) return reply(404, { detail: "No such event" });
      const known = state.orders.find((o) => o.key === body.idempotencyKey && o.owner === who().username);
      if (known) return reply(202, { orderId: known.id, status: statusNow(known) });
      if (event.room && !body.admissionToken) return reply(403, { detail: "This event has a waiting room. Join the line first." });
      const category = event.categories.find((c) => c.id === body.categoryId);
      if (!category) return reply(409, { detail: "That category is not in this event." });
      const named = body.seatIds && body.seatIds.length ? body.seatIds : null;
      if (!category.layout && (named || body.bestAvailable)) return reply(400, { message: "This category has no numbered seats." });
      if (!named && counts(category).available < body.quantity) return reply(409, { title: "Sold out", orderStatus: "SOLD_OUT" });
      const order = { id: uuid(), key: body.idempotencyKey, eventId, categoryId: category.id, quantity: body.quantity, at: Date.now(), paid: null,
        owner: who().username, code: newCode() };
      if (category.layout) {
        // As Inventory does: the named seats must all be free, or the best free ones are picked.
        const found = named
          ? seatsOf(category).filter((s) => named.includes(s.id) && s.status === "AVAILABLE")
          : bestSeats(category, body.quantity, body.together !== false);
        if (!found || found.length !== body.quantity) order.refused = named ? "SEATS_TAKEN" : "NO_ADJACENT_SEATS";
        order.seats = order.refused ? [] : found.map((s) => s.label);
      }
      state.orders.unshift(order);
      save();
      return reply(202, { orderId: order.id, status: "PENDING" });
    },
    orders() {
      const me = who();
      return me ? reply(200, state.orders.filter((o) => o.owner === me.username).map(orderView)) : noLogin();
    },
    get(orderId) {
      if (!who()) return noLogin();
      const order = ownOrder(orderId);
      return order ? reply(200, orderView(order)) : reply(404, { detail: "Order not found" });
    },
    pay(orderId, card) {
      if (!who()) return noLogin();
      const order = ownOrder(orderId);
      if (!order) return reply(404, { detail: "Order not found" });
      if (order.paid) return reply(409, { detail: "This order is already paid or being paid." });
      if (statusNow(order) !== "HELD") return reply(409, { detail: "This order cannot be paid now." });
      order.paid = { card, at: Date.now() };
      save();
      return reply(202, { orderId, status: "PAYING" });
    },
    cancel(orderId) {
      if (!who()) return noLogin();
      const order = ownOrder(orderId);
      if (!order) return reply(404, { message: "Order not found" });
      const status = statusNow(order);
      if (status !== "HELD") return reply(409, { message: "Only an order that is held can be cancelled. This one is " + status + "." });
      order.cancelledAt = Date.now();
      save();
      return reply(200, orderView(order));
    },
  };
}

const noAdmin = () => reply(403, { message: "This needs an admin account." });

/** Every Manage events call needs the admin role, like the real service: 401 without a login, 403 for a normal account. */
function admins(api) {
  return Object.fromEntries(Object.entries(api).map(([name, call]) => [name, (...args) => {
    const me = who();
    if (!me) return noLogin();
    if (me.role !== "ADMIN") return noAdmin();
    return call(...args);
  }]));
}

export function adminApi() {
  return admins({
    events: () => reply(200, state.events.map(eventView)),
    event(eventId) {
      const event = findEvent(eventId);
      return event ? reply(200, eventView(event)) : reply(404, { message: "No such event" });
    },
    categories(eventId) {
      const event = findEvent(eventId);
      return event ? reply(200, event.categories.map(categoryView)) : reply(404, { message: "No such event" });
    },
    summary(eventId) {
      const event = findEvent(eventId);
      if (!event) return reply(404, { message: "No such event" });
      return reply(200, event.categories.map((c) => ({ id: c.id, name: c.name, total: c.total,
        kind: c.layout ? "RESERVED" : "GENERAL", ...counts(c) })));
    },
    createEvent(body) {
      if (!named(body.name)) return reply(400, { message: "The name cannot be empty" });
      if (!validInstant(body.startsAt)) return reply(400, { message: "The date and time are not a valid instant" });
      const event = {
        id: uuid(), name: body.name.trim(), createdAt: new Date().toISOString(), room: null, categories: [],
        venue: textOrNull(body.venue, 200), city: textOrNull(body.city, 100), startsAt: body.startsAt || null,
        description: textOrNull(body.description, 2000),
      };
      state.events.unshift(event);
      save();
      return reply(201, eventView(event));
    },
    updateEvent(eventId, body) {
      const event = findEvent(eventId);
      if (!event) return reply(404, { message: "No such event" });
      if ("name" in body && !named(body.name)) return reply(400, { message: "The name cannot be empty" });
      if ("startsAt" in body && !validInstant(body.startsAt)) return reply(400, { message: "The date and time are not a valid instant" });
      // A key that is absent stays as it is; null clears it.
      if ("name" in body) event.name = body.name.trim();
      if ("venue" in body) event.venue = textOrNull(body.venue, 200);
      if ("city" in body) event.city = textOrNull(body.city, 100);
      if ("startsAt" in body) event.startsAt = body.startsAt || null;
      if ("description" in body) event.description = textOrNull(body.description, 2000);
      save();
      return reply(200, eventView(event));
    },
    deleteEvent(eventId) {
      const event = findEvent(eventId);
      if (!event) return reply(404, { message: "No such event" });
      if (event.categories.some((c) => hasOrders(c.id))) {
        return reply(409, { message: "A category of this event has tickets held or sold, so the event cannot be deleted." });
      }
      state.events.splice(state.events.indexOf(event), 1);
      save();
      return reply(204);
    },
    createCategory(eventId, body) {
      const event = findEvent(eventId);
      if (!event) return reply(404, { message: "No such event" });
      const layout = body.layout;
      const total = layout ? layout.rows * layout.seatsPerRow : body.total;
      if (!named(body.name) || !whole(total) || !whole(body.price)) {
        return reply(400, { message: "A category needs a name, a total of at least 1 and a price of at least 1." });
      }
      const category = { id: uuid(), name: body.name.trim(), total, price: body.price };
      if (layout) category.layout = { rows: layout.rows, seatsPerRow: layout.seatsPerRow, section: textOrNull(layout.section, 40) || "" };
      event.categories.push(category);
      save();
      return reply(201, categoryView(category));
    },
    updateCategory(categoryId, body) {
      const found = findCategory(categoryId);
      if (!found) return reply(404, { message: "No such category" });
      const { category } = found;
      if (body.name !== undefined && !named(body.name)) return reply(400, { message: "The name cannot be empty" });
      if (body.price !== undefined && !whole(body.price)) return reply(400, { message: "The price must be at least 1" });
      if (body.total !== undefined) {
        if (!whole(body.total)) return reply(400, { message: "The total must be at least 1" });
        if (category.layout && body.total !== category.total) {
          return reply(409, { message: "The total of a category with numbered seats is its number of seats." });
        }
        const used = category.total - counts(category).available;
        if (body.total < used) {
          return reply(409, { message: "The total cannot go below the tickets held or sold (" + used + ")." });
        }
      }
      if (body.name !== undefined) category.name = body.name.trim();
      if (body.price !== undefined) category.price = body.price;
      if (body.total !== undefined) category.total = body.total;
      save();
      return reply(200, categoryView(category));
    },
    deleteCategory(categoryId) {
      const found = findCategory(categoryId);
      if (!found) return reply(404, { message: "No such category" });
      if (hasOrders(categoryId)) return reply(409, { message: "This category has tickets held or sold, so it cannot be deleted." });
      found.event.categories.splice(found.event.categories.indexOf(found.category), 1);
      save();
      return reply(204);
    },
    room(eventId) {
      const event = findEvent(eventId);
      if (!event) return reply(404, { message: "No such event" });
      return reply(200, event.room ? roomView(event.room) : { open: false });
    },
    async setRoom(eventId, body) {
      const event = findEvent(eventId);
      if (!event) return reply(404, { message: "No such event" });
      if (!body.open) {
        event.room = null;
        save();
        return reply(200, { open: false });
      }
      if (!Number.isInteger(body.rate) || body.rate < 1 || body.rate > MAX_RATE) {
        return reply(400, { message: "The admit rate must be between 1 and " + MAX_RATE + " per second" });
      }
      if (event.categories.length === 0) {
        return reply(409, { message: "The event has no categories, so there is nothing to put behind a room" });
      }
      if (body.adaptive && !(whole(body.minRate) && whole(body.maxRate) && body.minRate <= body.rate
        && body.rate <= body.maxRate && body.maxRate <= MAX_RATE)) {
        return reply(400, { message: "An adaptive room needs 1 <= lowest rate <= starting rate <= highest rate <= " + MAX_RATE });
      }
      const before = event.room || {};
      // As the gateway does it: leaving the time out keeps the room's. A new time starts a new draw, with a new seed
      // unless buyers are already waiting and have been shown the commitment to the old one.
      const newTime = Boolean(body.opensAt) && body.opensAt !== before.opensAt;
      const waiting = inLobby(before) ? before.lobby : [];
      const seed = newTime && waiting.length === 0 ? toHex(crypto.getRandomValues(new Uint8Array(16))) : before.seed;
      event.room = {
        rate: body.rate,
        opensAt: body.opensAt || before.opensAt || null,
        lobby: newTime ? waiting : before.lobby || [],
        seed,
        drawCommitment: seed ? await sha256(seed) : undefined,
        adaptive: body.adaptive
          ? { minRate: body.minRate, maxRate: body.maxRate, targetP95Ms: body.targetP95Ms || 1000, checkedAt: Date.now() }
          : null,
      };
      save();
      return reply(200, roomView(event.room));
    },
  });
}

/** Rebut Pay: any code holder may look up and pay, with or without an account, as with a bank virtual account. */
export function payApi() {
  const find = (code) => state.orders.find((o) => o.code === String(code).replace(/[\s-]/g, ""));
  const gone = (order) => {
    const status = statusNow(order);
    if (status === "CANCELLED") return "This payment code was cancelled.";
    if (status === "EXPIRED") return "This payment code has expired.";
    return "This payment code has already been paid.";
  };
  return {
    look(code) {
      const order = find(code);
      if (!order) return reply(404, { message: "No payment with this code" });
      const found = findCategory(order.categoryId);
      const status = statusNow(order);
      const event = found ? found.event : null;
      return reply(200, {
        paymentCode: order.code, orderId: order.id, status, amount: found ? found.category.price * order.quantity : null,
        paymentExpiresAt: new Date(order.at + PENDING_MS + HOLD_MS).toISOString(), categoryId: order.categoryId, quantity: order.quantity,
        payable: status === "HELD", eventId: event ? event.id : null, eventName: event ? event.name : null,
        categoryName: found ? found.category.name : null, venue: event ? event.venue || null : null, city: event ? event.city || null : null,
        startsAt: event ? event.startsAt || null : null, serverTime: Date.now(),
      });
    },
    pay(code, card, key) {
      const order = find(code);
      if (!order) return reply(404, { message: "No payment with this code" });
      // The same key as the click that paid it answers the same again, like the real idempotent pay.
      if (order.paid && order.payKey === key) return reply(202, { orderId: order.id, status: "PAYING" });
      if (statusNow(order) !== "HELD" || order.paid) return reply(410, { message: gone(order) });
      order.paid = { card, at: Date.now() };
      order.payKey = key;
      save();
      return reply(202, { orderId: order.id, status: "PAYING" });
    },
  };
}

// Development and static hosting only (?fixture): the store and the Manage events page answered by the browser itself,
// with no backend. The events, prices, queue and payments are made up here. The state lives in sessionStorage so an
// event created on the admin page shows up in the store of the same tab. Every number here is invented for the page.
import { HOLD_MS, PENDING_MS, statusOf } from "./fixture.js";

const KEY = "rebut-fixture-store";
const LATENCY_MS = 150;
const QUEUE_STEPS = 3;
const MAX_TICKETS = 4;
const MAX_RATE = 100;
// The hold, the margin and two minutes, like the demo service's own follow limit.
const FOLLOW_SECONDS = HOLD_MS / 1000 + 15 + 120;
const HELD_LIKE = ["HELD", "PAYING", "PAYMENT_CHECKING", "CONFIRMING"];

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

function statusNow(order) {
  return order.cancelledAt ? "CANCELLED" : statusOf(order, Date.now());
}

function counts(category) {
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
  return { id: category.id, name: category.name, total: category.total, available: counts(category).available, price: category.price };
}

function hasOrders(categoryId) {
  return state.orders.some((o) => o.categoryId === categoryId);
}

function orderView(order) {
  const found = findCategory(order.categoryId);
  return {
    orderId: order.id, status: statusNow(order), categoryId: order.categoryId, quantity: order.quantity,
    holdExpiresAt: new Date(order.at + PENDING_MS + HOLD_MS).toISOString(), failureReason: null,
    amount: found ? found.category.price * order.quantity : null, createdAt: new Date(order.at).toISOString(), serverTime: Date.now(),
  };
}

const named = (name) => typeof name === "string" && name.trim() !== "";
const whole = (n) => Number.isInteger(n) && n >= 1;

export function storeApi() {
  return {
    events: () => reply(200, state.events.map(eventView)),
    event(eventId) {
      const event = findEvent(eventId);
      return event ? reply(200, eventView(event)) : reply(404, { detail: "No such event" });
    },
    categories(eventId) {
      const event = findEvent(eventId);
      return event ? reply(200, event.categories.map(categoryView)) : reply(404, { detail: "No such event" });
    },
    join(eventId) {
      const event = findEvent(eventId);
      if (!event) return reply(404, { detail: "No such event" });
      if (!event.room) return reply(200, { status: "CLOSED" });
      places.set(eventId, QUEUE_STEPS);
      return reply(200, { status: "WAITING", position: QUEUE_STEPS, estimatedWaitSeconds: 2, pollAfterSeconds: 1 });
    },
    me(eventId) {
      let place = places.get(eventId);
      if (place === undefined) return reply(200, { status: "NOT_IN_QUEUE" });
      place -= 1;
      places.set(eventId, place);
      if (place > 0) return reply(200, { status: "WAITING", position: place, estimatedWaitSeconds: 1, pollAfterSeconds: 1 });
      return reply(200, { status: "ADMITTED", admissionToken: "fixture-token" });
    },
    order(eventId, body) {
      const event = findEvent(eventId);
      if (!event) return reply(404, { detail: "No such event" });
      const known = state.orders.find((o) => o.key === body.idempotencyKey);
      if (known) return reply(202, { orderId: known.id, status: statusNow(known) });
      if (event.room && !body.admissionToken) return reply(403, { detail: "This event has a waiting room. Join the line first." });
      const category = event.categories.find((c) => c.id === body.categoryId);
      if (!category) return reply(409, { detail: "That category is not in this event." });
      if (counts(category).available < body.quantity) return reply(409, { title: "Sold out", orderStatus: "SOLD_OUT" });
      const order = { id: uuid(), key: body.idempotencyKey, eventId, categoryId: category.id, quantity: body.quantity, at: Date.now(), paid: null };
      state.orders.unshift(order);
      save();
      return reply(202, { orderId: order.id, status: "PENDING" });
    },
    orders: () => reply(200, state.orders.map(orderView)),
    get(orderId) {
      const order = state.orders.find((o) => o.id === orderId);
      return order ? reply(200, orderView(order)) : reply(404, { detail: "Order not found" });
    },
    pay(orderId, card) {
      const order = state.orders.find((o) => o.id === orderId);
      if (!order) return reply(404, { detail: "Order not found" });
      if (order.paid) return reply(409, { detail: "This order is already paid or being paid." });
      if (statusNow(order) !== "HELD") return reply(409, { detail: "This order cannot be paid now." });
      order.paid = { card, at: Date.now() };
      save();
      return reply(202, { orderId, status: "PAYING" });
    },
    cancel(orderId) {
      const order = state.orders.find((o) => o.id === orderId);
      if (!order) return reply(404, { message: "Order not found" });
      const status = statusNow(order);
      if (status !== "HELD") return reply(409, { message: "Only an order that is held can be cancelled. This one is " + status + "." });
      order.cancelledAt = Date.now();
      save();
      return reply(200, orderView(order));
    },
  };
}

export function adminApi() {
  return {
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
      return reply(200, event.categories.map((c) => ({ id: c.id, name: c.name, total: c.total, ...counts(c) })));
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
      if (!named(body.name) || !whole(body.total) || !whole(body.price)) {
        return reply(400, { message: "A category needs a name, a total of at least 1 and a price of at least 1." });
      }
      const category = { id: uuid(), name: body.name.trim(), total: body.total, price: body.price };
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
      return reply(200, event.room ? { open: true, rate: event.room.rate } : { open: false });
    },
    setRoom(eventId, body) {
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
      event.room = { rate: body.rate };
      save();
      return reply(200, { open: true, rate: body.rate });
    },
  };
}

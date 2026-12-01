// Development only: fake snapshots so the page can be checked without the stack. None of these numbers are real.
// On rush.html, ?fixture&idle shows the page with no event, ?fixture&noroom skips the waiting room, ?fixture&limit makes the
// first call of the Buy it yourself panel answer 429, ?fixture&end lets the rush finish after its 20 s (combine with t=)
// and settle the three promises.
const SIZES = [["north", "North stand", 105], ["east", "East stand", 75], ["south", "South stand", 75], ["west", "West stand", 45]];
const RUSH_SECONDS = 20;
// How long the pretend hold lasts and how long each pretend step of an order takes. Made up for the page.
// ?hold=8 shortens the hold to 8 seconds, to see an expired payment code without waiting two minutes.
const heldSeconds = Number(new URLSearchParams(location.search).get("hold"));
export const HOLD_MS = heldSeconds > 0 ? heldSeconds * 1000 : 120000;
export const PENDING_MS = 1000;
const LATENCY_MS = 250;
// With &end the last promise is still being checked for this long after the rush ends, as the real one is.
const LAST_CHECK_MS = 2000;

const params = new URLSearchParams(location.search);
const orders = new Map();

/** What the pretend gateway would say about an order now, from the time since it was placed or paid. */
export function statusOf(order, now) {
  if (now - order.at < PENDING_MS) return "PENDING";
  if (!order.paid) return now - order.at < PENDING_MS + HOLD_MS ? "HELD" : "EXPIRED";
  const since = now - order.paid.at;
  switch (order.paid.card) {
    case "ok":
      return since < 1000 ? "PAYING" : "CONFIRMED";
    case "decline":
      return since < 1000 ? "PAYING" : "PAYMENT_FAILED";
    case "slow":
      return since < 1500 ? "PAYING" : since < 6000 ? "PAYMENT_CHECKING" : "CONFIRMED";
    default:
      return since < 1500 ? "PAYING" : since < 5000 ? "PAYMENT_CHECKING" : since < 7000 ? "CONFIRMING" : "CONFIRMED";
  }
}

function visitorTickets(id, now) {
  let sold = 0;
  let held = 0;
  for (const order of orders.values()) {
    if (order.categoryId !== id) continue;
    const status = statusOf(order, now);
    if (status === "CONFIRMED") sold += order.quantity;
    else if (["HELD", "PAYING", "PAYMENT_CHECKING", "CONFIRMING"].includes(status)) held += order.quantity;
  }
  return { sold, held };
}

/** The stands split the tickets asked for in the same shares as SIZES, the last stand taking what rounding left. */
function sizes(tickets) {
  const whole = SIZES.reduce((n, size) => n + size[2], 0);
  let left = tickets;
  return SIZES.map(([id, name, share], i) => {
    const total = i === SIZES.length - 1 ? left : Math.round((tickets * share) / whole);
    left -= total;
    return [id, name, total];
  });
}

function stands(progress, wave, now, tickets) {
  return sizes(tickets).map(([id, name, total], i) => {
    const mine = visitorTickets(id, now);
    const sold = Math.min(total - mine.held, Math.round(total * 0.88 * progress * (1 - i * 0.04)) + mine.sold);
    const held = Math.min(total - sold, Math.round(total * 0.14 * wave) + mine.held);
    return { id, name, total, available: total - sold - held, held, sold };
  });
}

/** What the form starts with and the largest values it may send, like /api/config. */
export const config = {
  defaults: { buyers: 200, tickets: 300, bots: 5, waitingRoom: !params.has("noroom"), admitRate: 20, rampSeconds: 10 },
  limits: { buyers: 500, tickets: 1000, bots: 20, admitRate: 100 },
  maxTicketsPerOrder: 4,
};

// The pretend rush: the form's values plus when it started and when Stop rush was pressed. null before the first start.
let run = null;

function stateOf(now) {
  if (!run) return "idle";
  if (run.stoppedAt !== null) return "stopped";
  return params.has("end") && now - run.startedAt >= RUSH_SECONDS * 1000 ? "finished" : "running";
}

function snapshot(now) {
  const state = stateOf(now);
  if (state === "idle") return idleSnapshot(now);
  const started = run.startedAt;
  const endedAt = state === "stopped" ? run.stoppedAt : state === "finished" ? started + RUSH_SECONDS * 1000 : null;
  const seconds = ((endedAt ?? now) - started) / 1000;
  const progress = Math.min(1, seconds / RUSH_SECONDS);
  const data = stands(progress * progress * (3 - 2 * progress), progress < 1 ? Math.sin(Math.PI * progress) : 0.2, now, run.tickets);
  const confirmed = data.reduce((n, d) => n + d.sold, 0);
  const visitorStatuses = {};
  let visitorConfirmed = 0;
  for (const order of orders.values()) {
    const status = statusOf(order, now);
    visitorStatuses[status] = (visitorStatuses[status] || 0) + 1;
    if (status === "CONFIRMED") visitorConfirmed += order.quantity;
  }
  const over = endedAt !== null;
  return {
    at: now,
    rush: { state, id: "fixture", eventId: "fixture", buyers: run.buyers, tickets: run.tickets, bots: run.bots,
      waitingRoom: run.waitingRoom, admitRate: run.admitRate, startedAt: started, endedAt },
    inventory: { status: "ok", data, reason: null },
    buyers: { phases: {}, total: 0 },
    orders: { byStatus: {}, soldOutInQueue: 0, confirmedTickets: confirmed - visitorConfirmed, tracked: 0,
      visitor: { byStatus: visitorStatuses, confirmedTickets: visitorConfirmed, tracked: orders.size } },
    room: { status: "none", data: null, reason: null },
    gateway: { buyerOrders: null, botOrders: null, visitorOrders: null, metrics: { status: "none", data: null, reason: null } },
    services: { status: "ok", data: [], reason: null },
    events: [],
    promises: params.has("end") || state === "stopped" ? promises(over, over && now - endedAt >= LAST_CHECK_MS) : [],
  };
}

function idleSnapshot(now) {
  return {
    at: now,
    rush: { state: "idle", id: null, eventId: null, buyers: 0, tickets: 0, bots: 0, waitingRoom: false, admitRate: 0, startedAt: 0, endedAt: null },
    inventory: { status: "none", data: null, reason: null },
    buyers: { phases: {}, total: 0 },
    orders: { byStatus: {}, soldOutInQueue: 0, confirmedTickets: 0, tracked: 0, visitor: { byStatus: {}, confirmedTickets: 0, tracked: 0 } },
    room: { status: "none", data: null, reason: null },
    gateway: { buyerOrders: null, botOrders: null, visitorOrders: null, metrics: { status: "none", data: null, reason: null } },
    services: { status: "ok", data: [], reason: null },
    events: [],
    promises: [],
  };
}

function promises(over, settled) {
  const status = (done) => (done ? "pass" : "pending");
  return [
    { number: 1, title: "Never oversell", status: status(over), detail: over ? "Never more sold than tickets." : "Checked while the rush runs.", rule: "Sold plus held never exceeds the tickets." },
    { number: 2, title: "Unpaid holds come back", status: status(over), detail: over ? "No ticket is held any more." : "Checked once the rush has ended.", rule: "A hold that is not paid is released." },
    { number: 3, title: "Never charged without tickets or a refund", status: status(settled), detail: settled ? "Every charge matches a ticket." : "Checking the bank.", rule: "Every charge has tickets or a refund." },
  ];
}

/** ?fixture starts at 0 s; ?fixture&t=10 starts the rush as if it began 10 s ago. ?fixture&idle waits for Start rush. */
export function start(render) {
  const offset = Number(params.get("t")) || 0;
  if (!params.has("idle")) run = { ...config.defaults, startedAt: Date.now() - offset * 1000, stoppedAt: null };
  const tick = () => render(snapshot(Date.now()));
  tick();
  setInterval(tick, 500);
}

/** Start rush and Stop rush, answered by the page itself like POST /api/rush and /api/rush/stop. */
export function rushApi() {
  const later = (value) => new Promise((resolve) => setTimeout(() => resolve(value), LATENCY_MS));
  return {
    async start(request) {
      await later();
      if (stateOf(Date.now()) === "running") throw new Error("A rush is already running. Stop it first.");
      // The same bounds as RushRequest on the demo service.
      const mins = { buyers: 1, tickets: 8, bots: 0, admitRate: 1 };
      for (const name of Object.keys(mins)) {
        if (name === "admitRate" && !request.waitingRoom) continue;
        const value = request[name];
        if (!Number.isInteger(value) || value < mins[name] || value > config.limits[name]) {
          throw new Error(name + " must be between " + mins[name] + " and " + config.limits[name]);
        }
      }
      run = { ...request, startedAt: Date.now(), stoppedAt: null };
      return { id: "fixture", eventId: "fixture" };
    },
    async stop() {
      await later();
      if (stateOf(Date.now()) !== "running") return { stopped: false };
      run.stoppedAt = Date.now();
      return { stopped: true };
    },
  };
}

/** The Buy it yourself calls, answered by the page itself after a short pause, like the demo service would. */
export function buyApi() {
  let limitNext = params.has("limit");
  let place = null;
  const reply = (status, body, retryAfter = null) =>
    new Promise((resolve) => setTimeout(() => resolve({ status, body, retryAfter }), LATENCY_MS));
  const limited = () => reply(429, { detail: "Too many requests, retry later" }, 3);
  const id = () => (crypto.randomUUID ? crypto.randomUUID() : "00000000-0000-4000-8000-" + Date.now().toString(16).padStart(12, "0").slice(-12));

  function view(order) {
    const now = Date.now();
    const status = statusOf(order, now);
    return {
      orderId: order.id, status, categoryId: order.categoryId, quantity: order.quantity,
      holdExpiresAt: new Date(order.at + PENDING_MS + HOLD_MS).toISOString(), failureReason: null, amount: null, serverTime: now,
    };
  }

  return {
    join() {
      if (limitNext) {
        limitNext = false;
        return limited();
      }
      if (params.has("noroom")) return reply(200, { status: "CLOSED" });
      place = 3;
      return reply(200, { status: "WAITING", position: place, estimatedWaitSeconds: 2, pollAfterSeconds: 1 });
    },
    me() {
      if (place === null) return reply(200, { status: "NOT_IN_QUEUE" });
      place -= 1;
      if (place > 0) return reply(200, { status: "WAITING", position: place, estimatedWaitSeconds: 1, pollAfterSeconds: 1 });
      return reply(200, { status: "ADMITTED", admissionToken: "fixture-token" });
    },
    order(body) {
      const known = [...orders.values()].find((o) => o.key === body.idempotencyKey);
      if (known) return reply(202, { orderId: known.id, status: statusOf(known, Date.now()) });
      const order = { id: id(), key: body.idempotencyKey, categoryId: body.categoryId, quantity: body.quantity, at: Date.now(), paid: null };
      orders.set(order.id, order);
      return reply(202, { orderId: order.id, status: "PENDING" });
    },
    get(orderId) {
      const order = orders.get(orderId);
      return order ? reply(200, view(order)) : reply(404, { detail: "Order not found" });
    },
    pay(orderId, card) {
      const order = orders.get(orderId);
      if (!order) return reply(404, { detail: "Order not found" });
      if (order.paid) return reply(409, { detail: "This order is already paid or being paid." });
      if (statusOf(order, Date.now()) !== "HELD") return reply(409, { detail: "This order cannot be paid now." });
      order.paid = { card, at: Date.now() };
      return reply(202, { orderId, status: "PAYING" });
    },
  };
}

// Fake snapshots so the page runs without the stack, for development and the static demo. A small model plays the
// rush from the form's values. None of these numbers are real.
// On rush.html, ?fixture&idle shows the page with no event, ?fixture&noroom skips the waiting room, ?fixture&limit makes the
// first call of the Buy it yourself panel answer 429, ?fixture&end ends the rush after 20 s at the latest (combine with t=)
// and settles the three promises. Without &end a rush ends when every buyer is done or the tickets are gone.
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

/* Numbered seats: 20 to a row, row A first, as in a real rush. A seat is its index among its stand's seats. */

const SEATS_PER_ROW = 20;
const seatRank = (i) => Math.floor(i / SEATS_PER_ROW) * 10000 + Math.abs(2 * (i % SEATS_PER_ROW) - (SEATS_PER_ROW - 1));
const rowName = (r) => (r < 26 ? String.fromCharCode(65 + r)
  : String.fromCharCode(64 + Math.floor(r / 26), 65 + (r % 26)));
const seatLabel = (i) => rowName(Math.floor(i / SEATS_PER_ROW)) + ((i % SEATS_PER_ROW) + 1);

/** One letter per seat (A, H or S) that matches the stand's counts, the visitor's own seats among them. */
function seatStates(stand, sold, held, now) {
  const states = new Array(stand.total).fill("A");
  for (const order of orders.values()) {
    if (order.categoryId !== stand.id || !order.seats) continue;
    const status = statusOf(order, now);
    const mark = status === "CONFIRMED" ? "S" : ["HELD", "PAYING", "PAYMENT_CHECKING", "CONFIRMING"].includes(status) ? "H" : null;
    if (!mark) continue;
    for (const i of order.seats) states[i] = mark;
    if (mark === "S") sold -= order.seats.length;
    else held -= order.seats.length;
  }
  for (const i of stand.order) {
    if (states[i] !== "A") continue;
    if (sold > 0) {
      states[i] = "S";
      sold--;
    } else if (held > 0) {
      states[i] = "H";
      held--;
    }
  }
  return states.join("");
}

/** The best free seats side by side in one row, or any free ones when no row has room. */
function bestSeats(stand, quantity, now) {
  const mine = visitorTickets(stand.id, now);
  const states = seatStates(stand, stand.confirmed.t + mine.sold, heldOf(stand) + mine.held, now);
  const free = [...states].map((state, i) => (state === "A" ? i : -1)).filter((i) => i >= 0);
  let best = null;
  let score = Infinity;
  for (let at = 0; at + quantity <= free.length; at++) {
    const run = free.slice(at, at + quantity);
    const together = run.every((seat, n) => seat === run[0] + n
      && Math.floor(seat / SEATS_PER_ROW) === Math.floor(run[0] / SEATS_PER_ROW));
    const sum = run.reduce((total, seat) => total + seatRank(seat), 0);
    if (together && sum < score) {
      best = run;
      score = sum;
    }
  }
  return best || free.slice(0, quantity);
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

/** What the form starts with and the largest values it may send, like /api/config. */
// Far larger than the real stack's defaults, because nothing runs behind this model. An admit rate of 200 keeps buyers
// coming long enough for released holds to be bought again, so the stands nearly sell out.
export const config = {
  defaults: { buyers: 20000, tickets: 2000, bots: 200, waitingRoom: !params.has("noroom"), admitRate: 200, rampSeconds: 10,
    numberedSeats: params.has("seats") },
  limits: { buyers: 100000, tickets: 10000, bots: 500, admitRate: 2000, rampSeconds: 120 },
  maxTicketsPerOrder: 4,
};

// The pretend rush is a small model stepped every DT seconds. Buyers are counted in groups, never one by one, and each
// stand keeps a few pools of orders as { o: orders, t: tickets }, so a step costs the same for 10 buyers or 100000.
const DT = 0.5;
// Mean seconds an order spends in each step of the way, and how long the bots hammer the gateway.
const ORDER_S = 1;
const THINK_S = 4;
const PAY_S = 1.2;
const CHECK_S = 2;
const CONFIRM_S = 1.5;
const BOT_SECONDS = 30;
const BOT_RATE = 10;
// An unpaid hold comes back after this many steps. The real hold is longer; a short rush here would never show it.
const HOLD_STEPS = 24;
const GIVE_UP = 0.12;
const DECLINE = 0.06;
const CUT_OFF_SECONDS = 1800;
// Which stand buyers want first, so the stands do not all sell out at the same moment.
const POPULARITY = [1.3, 1, 0.9, 0.7];

const pool = () => ({ o: 0, t: 0 });

/** Takes n orders, and their tickets in proportion, out of a pool. */
function take(from, n) {
  n = Math.min(n, from.o);
  if (n <= 0) return pool();
  const t = n === from.o ? from.t : Math.round((from.t * n) / from.o);
  from.o -= n;
  from.t -= t;
  return { o: n, t };
}

function put(into, part) {
  into.o += part.o;
  into.t += part.t;
}

function seeded(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = Math.imul(a ^ (a >>> 15), 1 | a);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

const latencyOf = () => ({ count: 0, p50: null, p95: null, max: null });
const tallyOf = () => ({ accepted: 0, limited: 0, forbidden: 0, unavailable: 0, other: 0 });

function newSim(run) {
  const stands = sizes(run.tickets).map(([id, name, total]) => ({
    id, name, total, logged: false, confirmed: pool(), held: pool(), paying: pool(), checking: pool(), confirming: pool(),
    unpaid: pool(), ring: Array.from({ length: HOLD_STEPS }, pool),
  }));
  if (run.numberedSeats) {
    const jitter = seeded(run.tickets * 31 + 1);
    // The order the pretend buyers take seats in: mostly from the front and the middle of a row, with some noise.
    for (const stand of stands) {
      stand.order = Array.from({ length: stand.total }, (_, i) => [i, seatRank(i) + jitter() * 60000])
        .sort((a, b) => a[1] - b[1]).map(([i]) => i);
    }
  }
  const weights = stands.map((stand, i) => stand.total * POPULARITY[i]);
  const whole = weights.reduce((n, w) => n + w, 0);
  let cumulative = 0;
  return {
    t: 0, n: 0, rng: seeded(run.buyers * 7919 + run.tickets), stands,
    shares: weights.map((w) => (cumulative += w / whole)),
    scheduled: run.buyers, queued: 0, ordering: 0, done: 0, left: 0, halted: false, quiet: false, soldOutNow: false, soldOutAll: false,
    soldOutInQueue: 0, soldOutOrders: 0, failed: 0, expired: 0, placed: 0, joined: 0, admitted: 0, limitedAll: 0, refused: 0,
    buyerOrders: tallyOf(), botOrders: tallyOf(), pressure: 0, buyerLatency: latencyOf(), botLatency: latencyOf(),
  };
}

const heldOf = (st) => st.held.t + st.paying.t + st.checking.t + st.confirming.t + st.unpaid.t;
const availableOf = (st) => st.total - st.confirmed.t - heldOf(st);
const payersOf = (st) => st.held.o + st.paying.o + st.checking.o + st.confirming.o;

/** Newest first, like the real event log. */
function log(run, kind, text, at) {
  run.events.unshift({ at: Math.round(at), kind, text });
  if (run.events.length > 60) run.events.pop();
}

function newRun(settings, startedAt) {
  const run = { ...settings, startedAt, stoppedAt: null, endedAt: null, events: [], seen: {} };
  run.sim = newSim(run);
  if (run.waitingRoom) log(run, "room", "Waiting room opened, letting in " + run.admitRate + " buyers per second.", startedAt);
  log(run, "rush", "Rush started: " + run.buyers + " buyers, " + run.tickets + " tickets in " + SIZES.length + " stands, " + run.bots
    + " bots, waiting room " + (run.waitingRoom ? "on" : "off") + ".", startedAt);
  return run;
}

/** Moves a latency sample toward what the load says now; the max only grows. */
function observe(l, count, p50, p95, rng) {
  l.count += count;
  if (count === 0) return;
  const jitter = 0.9 + 0.2 * rng();
  l.raw50 = l.raw50 === undefined ? p50 * jitter : 0.7 * l.raw50 + 0.3 * p50 * jitter;
  l.raw95 = l.raw95 === undefined ? p95 * jitter : 0.7 * l.raw95 + 0.3 * p95 * jitter;
  l.rawMax = Math.max(l.rawMax ?? 0, l.raw95 * (1.2 + 0.6 * rng()));
}

function latencyView(l) {
  if (l.count === 0 || l.raw50 === undefined) return latencyOf();
  const p50 = Math.round(l.raw50);
  const p95 = Math.max(p50, Math.round(l.raw95));
  return { count: l.count, p50, p95, max: Math.max(p95, Math.round(l.rawMax)) };
}

/** Buyers or bots ask for tickets and each stand answers from what it has left. Returns how many orders were refused. */
function place(run, n, byBuyers, at) {
  const s = run.sim;
  let refused = 0;
  let before = 0;
  s.stands.forEach((st, i) => {
    const cut = Math.round(s.shares[i] * n);
    const asked = cut - before;
    before = cut;
    if (asked <= 0) return;
    const average = 1.6 + 1.2 * s.rng();
    const room = availableOf(st);
    let orders = asked;
    let tickets = Math.max(asked, Math.round(asked * average));
    if (room <= 0) {
      orders = 0;
      tickets = 0;
    } else if (tickets > room) {
      tickets = room;
      orders = Math.min(asked, tickets, Math.max(1, Math.round(room / average)));
    }
    refused += asked - orders;
    s.placed += orders;
    if (orders > 0 && byBuyers) put(st.held, { o: orders, t: tickets });
    else if (orders > 0) {
      put(st.unpaid, { o: orders, t: tickets });
      put(st.ring[s.n % HOLD_STEPS], { o: orders, t: tickets });
    }
  });
  s.soldOutOrders += refused;
  for (const st of s.stands) {
    if (availableOf(st) <= 0 && !st.logged) {
      st.logged = true;
      log(run, "sold-out", st.name + " has no tickets left.", at);
    }
  }
  if (!s.soldOutAll && s.stands.every((st) => availableOf(st) <= 0)) {
    s.soldOutAll = true;
    log(run, "sold-out", "Sold out: every stand has no tickets left to hold.", at);
  }
  return refused;
}

/** Stop rush, or the end of the fixed time: whoever has not ordered yet gives up, orders already placed settle. */
function halt(s) {
  s.left += s.scheduled + s.queued + s.ordering;
  s.scheduled = 0;
  s.queued = 0;
  s.ordering = 0;
  s.halted = true;
}

function finish(run, at, text) {
  run.sim.halted = true;
  run.endedAt = Math.round(at);
  log(run, "rush", text, at);
  if (run.waitingRoom) log(run, "room", "Waiting room closed.", at);
}

function step(run) {
  const s = run.sim;
  const rnd = (x) => Math.floor(x + s.rng());
  const t = s.t;
  const slot = s.n % HOLD_STEPS;
  s.t += DT;
  const at = run.startedAt + s.t * 1000;
  const running = !s.halted;

  // Later steps of an order first, so nothing moves through two steps in one tick.
  for (const st of s.stands) {
    const back = st.ring[slot];
    st.ring[slot] = pool();
    st.unpaid.o -= back.o;
    st.unpaid.t -= back.t;
    s.expired += back.o;

    const confirmed = take(st.confirming, rnd((st.confirming.o * DT) / CONFIRM_S));
    put(st.confirmed, confirmed);
    s.done += confirmed.o;

    const checked = take(st.checking, rnd((st.checking.o * DT) / CHECK_S));
    put(st.confirming, take(checked, rnd(checked.o * 0.7)));
    put(st.confirmed, checked);
    s.done += checked.o;

    const paid = take(st.paying, rnd((st.paying.o * DT) / PAY_S));
    const declined = take(paid, rnd(paid.o * DECLINE));
    s.failed += declined.o;
    s.left += declined.o;
    const quick = take(paid, rnd(paid.o * 0.3));
    put(st.confirmed, quick);
    s.done += quick.o;
    put(st.checking, paid);

    const thought = take(st.held, rnd((st.held.o * DT) / THINK_S));
    const gaveUp = take(thought, rnd(thought.o * GIVE_UP));
    s.left += gaveUp.o;
    put(st.unpaid, gaveUp);
    put(st.ring[slot], gaveUp);
    put(st.paying, thought);
  }

  s.soldOutNow = s.stands.every((st) => availableOf(st) <= 0);
  if (running) {
    const arriving = t + DT >= run.rampSeconds ? s.scheduled : Math.min(s.scheduled, rnd((run.buyers * DT) / run.rampSeconds));
    s.scheduled -= arriving;
    if (run.waitingRoom) {
      s.joined += arriving;
      s.queued += arriving;
      if (s.soldOutNow) {
        s.left += s.queued;
        s.soldOutInQueue += s.queued;
        s.queued = 0;
      }
      const letIn = Math.min(s.queued, rnd(run.admitRate * DT));
      s.queued -= letIn;
      s.ordering += letIn;
      s.admitted += letIn;
    } else s.ordering += arriving;
  }

  const asking = Math.min(s.ordering, rnd((s.ordering * DT) / ORDER_S));
  const busy = Math.min(1, asking / DT / 1200);
  const limited = Math.min(asking, rnd(asking * 0.35 * busy));
  const placing = asking - limited;
  s.buyerOrders.limited += limited;
  s.buyerOrders.accepted += placing;
  s.limitedAll += limited;
  s.ordering -= placing;
  s.left += place(run, placing, true, at);

  let attempts = 0;
  if (running && run.bots > 0 && t < BOT_SECONDS) {
    attempts = rnd(run.bots * BOT_RATE * DT);
    const accepted = run.waitingRoom ? 0 : Math.min(attempts, rnd(attempts * 0.03));
    const other = run.waitingRoom ? 0 : Math.min(attempts - accepted, rnd(attempts * 0.01));
    const forbidden = run.waitingRoom ? Math.min(attempts, rnd(attempts * 0.86)) : 0;
    const limitedBots = attempts - accepted - other - forbidden;
    s.botOrders.accepted += accepted;
    s.botOrders.other += other;
    s.botOrders.forbidden += forbidden;
    s.botOrders.limited += limitedBots;
    s.limitedAll += limitedBots;
    s.refused += forbidden;
    place(run, accepted, false, at);
  }

  s.pressure = 0.6 * s.pressure + 0.4 * Math.min(1, (asking / DT + (attempts / DT) * 0.3) / 1000);
  const cold = 1 + 1.2 * Math.exp(-t / 6);
  const buyers50 = (30 + 170 * s.pressure) * cold;
  observe(s.buyerLatency, asking, buyers50, buyers50 * (2 + 1.5 * s.pressure), s.rng);
  const bots50 = ((run.waitingRoom ? 8 : 20) + 40 * s.pressure) * cold;
  observe(s.botLatency, attempts, bots50, bots50 * (2 + 2 * s.pressure), s.rng);
  s.n += 1;

  const waiting = s.stands.reduce((n, st) => n + payersOf(st), 0);
  const done = "Rush finished: every buyer is done or gave up.";
  if (running) {
    if (params.has("end") && s.t >= RUSH_SECONDS) {
      halt(s);
      finish(run, at, done);
    } else if (s.t >= CUT_OFF_SECONDS) {
      halt(s);
      log(run, "error", "The rush was cut off after " + CUT_OFF_SECONDS / 60 + " minutes.", at);
      finish(run, at, done);
    } else if (s.scheduled + s.queued + s.ordering + waiting === 0 && (run.bots === 0 || s.t >= BOT_SECONDS)) {
      finish(run, at, done);
    }
  }
  if (s.halted && waiting === 0 && s.stands.every((st) => st.unpaid.o === 0)) s.quiet = true;
}

/** Steps the model up to now. Once a rush is over and its last hold is back there is nothing left to move. */
function advance(now) {
  if (!run) return;
  const s = run.sim;
  const target = (now - run.startedAt) / 1000;
  for (let guard = 0; s.t + DT <= target + 1e-9 && guard < 4000 && !s.quiet; guard++) step(run);
}

// The pretend rush: the form's values, when it started and when Stop rush was pressed. null before the first start.
let run = null;

function stateOf(now) {
  if (!run) return "idle";
  advance(now);
  if (run.stoppedAt !== null) return "stopped";
  return run.endedAt !== null ? "finished" : "running";
}

// The real service list. Docker's state is shown for all of them here, but nothing can be killed on a static site.
const SERVICES = ["gateway", "order-service", "inventory-service", "payment-service", "notification-service", "fake-bank", "redis"];

function servicesView(numbers) {
  return SERVICES.map((name) => ({
    name, state: "running", controllable: false, responding: name === "fake-bank" || name === "redis" ? null : true, numbers: numbers[name] || {},
  }));
}

function snapshot(now) {
  const state = stateOf(now);
  if (state === "idle") return idleSnapshot(now);
  const s = run.sim;
  const over = run.endedAt !== null;
  const data = s.stands.map((st) => {
    const mine = visitorTickets(st.id, now);
    const sold = Math.min(st.total, st.confirmed.t + mine.sold);
    const held = Math.min(st.total - sold, heldOf(st) + mine.held);
    return { id: st.id, name: st.name, total: st.total, available: st.total - sold - held, held, sold };
  });
  const sum = (pick) => s.stands.reduce((n, st) => n + pick(st), 0);
  const confirmedOrders = sum((st) => st.confirmed.o);
  const byStatus = {};
  const count = (key, n) => {
    if (n > 0) byStatus[key] = n;
  };
  count("HELD", sum((st) => st.held.o + st.unpaid.o));
  count("PAYING", sum((st) => st.paying.o));
  count("PAYMENT_CHECKING", sum((st) => st.checking.o));
  count("CONFIRMING", sum((st) => st.confirming.o));
  count("CONFIRMED", confirmedOrders);
  count("PAYMENT_FAILED", s.failed);
  count("EXPIRED", s.expired);
  count("SOLD_OUT", s.soldOutOrders);
  const visitorStatuses = {};
  let visitorConfirmed = 0;
  for (const order of orders.values()) {
    const status = statusOf(order, now);
    visitorStatuses[status] = (visitorStatuses[status] || 0) + 1;
    if (status === "CONFIRMED") visitorConfirmed += order.quantity;
  }
  const paying = sum(payersOf);
  const drained = paying === 0 && sum((st) => st.unpaid.o) === 0;
  const list = promises(over, over && drained, over && drained && now - run.endedAt >= LAST_CHECK_MS);
  for (const promise of list) {
    const before = run.seen[promise.number];
    run.seen[promise.number] = promise.status;
    if (before && before !== promise.status && promise.status !== "pending") {
      log(run, "promise", "Promise " + promise.number + " (" + promise.title + "): " + promise.status.toUpperCase() + ".", now);
    }
  }
  return {
    at: now,
    rush: { state, id: "fixture", eventId: "fixture", buyers: run.buyers, tickets: run.tickets, bots: run.bots,
      waitingRoom: run.waitingRoom, admitRate: run.admitRate, startedAt: run.startedAt, endedAt: run.endedAt },
    inventory: { status: "ok", data, reason: null },
    seats: run.numberedSeats
      ? { status: "ok", reason: null,
          data: data.map((d, i) => ({ categoryId: d.id, states: seatStates(s.stands[i], d.sold, d.held, now) })) }
      : { status: "none", data: null, reason: null },
    buyers: { phases: { scheduled: s.scheduled, queued: s.queued, ordering: s.ordering, paying, done: s.done, left: s.left }, total: run.buyers },
    orders: { byStatus, soldOutInQueue: s.soldOutInQueue, confirmedTickets: sum((st) => st.confirmed.t),
      tracked: Object.values(byStatus).reduce((n, v) => n + v, 0),
      visitor: { byStatus: visitorStatuses, confirmedTickets: visitorConfirmed, tracked: orders.size } },
    room: run.waitingRoom
      ? { status: "ok", data: { open: state === "running", rate: run.admitRate, queued: s.queued, admitted: s.admitted, soldOut: s.soldOutNow }, reason: null }
      : { status: "none", data: null, reason: null },
    gateway: {
      buyerOrders: { ...s.buyerOrders }, botOrders: { ...s.botOrders }, visitorOrders: { ...tallyOf(), accepted: orders.size },
      metrics: { status: "ok", data: { rateLimited: s.limitedAll, tokenRefused: s.refused, joined: s.joined, admitted: s.admitted, sinceRushStart: true }, reason: null },
    },
    latency: { buyers: latencyView(s.buyerLatency), bots: latencyView(s.botLatency) },
    services: { status: "ok", data: servicesView({
      gateway: { "requests limited": s.limitedAll, "let in by the room": s.admitted },
      "order-service": { "orders confirmed": confirmedOrders, "orders expired": s.expired },
      "inventory-service": { "holds placed": s.placed, "holds rejected": s.soldOutOrders, "holds expired": s.expired },
      "payment-service": { "payments succeeded": confirmedOrders, "payments declined": s.failed, refunded: 0 },
      "notification-service": { "notifications sent": confirmedOrders },
    }), reason: null },
    events: run.events.slice(),
    promises: list,
  };
}

function idleSnapshot(now) {
  return {
    at: now,
    rush: { state: "idle", id: null, eventId: null, buyers: 0, tickets: 0, bots: 0, waitingRoom: false, admitRate: 0, startedAt: 0, endedAt: null },
    inventory: { status: "none", data: null, reason: null },
    seats: { status: "none", data: null, reason: null },
    buyers: { phases: {}, total: 0 },
    orders: { byStatus: {}, soldOutInQueue: 0, confirmedTickets: 0, tracked: 0, visitor: { byStatus: {}, confirmedTickets: 0, tracked: 0 } },
    room: { status: "none", data: null, reason: null },
    gateway: { buyerOrders: null, botOrders: null, visitorOrders: null, metrics: { status: "none", data: null, reason: null } },
    latency: { buyers: latencyOf(), bots: latencyOf() },
    services: { status: "ok", data: servicesView({}), reason: null },
    events: [],
    promises: [],
  };
}

function promises(over, drained, settled) {
  const status = (done) => (done ? "pass" : "pending");
  return [
    { number: 1, title: "Never oversell", status: status(over), detail: over ? "Never more sold than tickets." : "Checked while the rush runs.", rule: "Sold plus held never exceeds the tickets." },
    { number: 2, title: "Unpaid holds come back", status: status(drained), detail: drained ? "No ticket is held any more." : "Checked once the rush has ended.", rule: "A hold that is not paid is released." },
    { number: 3, title: "Never charged without tickets or a refund", status: status(settled), detail: settled ? "Every charge matches a ticket." : "Checking the bank.", rule: "Every charge has tickets or a refund." },
  ];
}

/** ?fixture starts at 0 s; ?fixture&t=10 starts the rush as if it began 10 s ago. ?fixture&idle waits for Start rush. */
export function start(render) {
  const offset = Number(params.get("t")) || 0;
  if (!params.has("idle")) run = newRun(config.defaults, Date.now() - offset * 1000);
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
      const settings = { ...config.defaults, ...request };
      const mins = { buyers: 1, tickets: 8, bots: 0, admitRate: 1, rampSeconds: 1 };
      for (const name of Object.keys(mins)) {
        if (name === "admitRate" && !settings.waitingRoom) continue;
        const value = settings[name];
        if (!Number.isInteger(value) || value < mins[name] || value > config.limits[name]) {
          throw new Error(name + " must be between " + mins[name] + " and " + config.limits[name]);
        }
      }
      run = newRun(settings, Date.now());
      return { id: "fixture", eventId: "fixture" };
    },
    async stop() {
      await later();
      const now = Date.now();
      if (stateOf(now) !== "running") return { stopped: false };
      run.stoppedAt = now;
      run.endedAt = now;
      halt(run.sim);
      log(run, "rush", "Rush stopped. Orders already placed are followed until they settle.", now);
      if (run.waitingRoom) log(run, "room", "Waiting room closed.", now);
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
      seats: order.seats && status !== "PENDING" ? order.seats.map(seatLabel) : [],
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
      const stand = run?.numberedSeats ? run.sim.stands.find((st) => st.id === body.categoryId) : null;
      if (stand) order.seats = bestSeats(stand, body.quantity, order.at);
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

// Development only: fake snapshots so the page can be checked without the stack. None of these numbers are real.
const SIZES = [["north", "North stand", 105], ["east", "East stand", 75], ["south", "South stand", 75], ["west", "West stand", 45]];
const RUSH_SECONDS = 20;

function stands(progress, wave) {
  return SIZES.map(([id, name, total], i) => {
    const sold = Math.round(total * 0.88 * progress * (1 - i * 0.04));
    const held = Math.min(total - sold, Math.round(total * 0.14 * wave));
    return { id, name, total, available: total - sold - held, held, sold };
  });
}

function snapshot(now, started) {
  const seconds = (now - started) / 1000;
  const progress = Math.min(1, seconds / RUSH_SECONDS);
  const data = stands(progress * progress * (3 - 2 * progress), progress < 1 ? Math.sin(Math.PI * progress) : 0.2);
  const confirmed = data.reduce((n, d) => n + d.sold, 0);
  return {
    at: now,
    rush: { state: "running", id: "fixture", eventId: "fixture", buyers: 200, tickets: 300, bots: 5, waitingRoom: false,
      admitRate: 20, startedAt: started, endedAt: null },
    inventory: { status: "ok", data, reason: null },
    buyers: { phases: {}, total: 0 },
    orders: { byStatus: {}, soldOutInQueue: 0, confirmedTickets: confirmed, tracked: 0 },
    room: { status: "none", data: null, reason: null },
    gateway: { buyerOrders: null, botOrders: null, metrics: { status: "none", data: null, reason: null } },
    services: { status: "ok", data: [], reason: null },
    events: [],
    promises: [],
  };
}

/** ?fixture starts at 0 s; ?fixture&t=10 starts the rush as if it began 10 s ago. */
export function start(render) {
  const offset = Number(new URLSearchParams(location.search).get("t")) || 0;
  const started = Date.now() - offset * 1000;
  const tick = () => render(snapshot(Date.now(), started));
  tick();
  setInterval(tick, 500);
}

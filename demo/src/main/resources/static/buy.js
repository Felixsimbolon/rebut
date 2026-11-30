// The Buy it yourself panel. It talks only to the demo service (or, with ?fixture, to the page's own simulation).
const $ = (id) => document.getElementById(id);

const FINAL = new Set(["CONFIRMED", "PAYMENT_FAILED", "REFUNDED", "SOLD_OUT", "FAILED"]);
const HELD_LIKE = new Set(["HELD", "PAYING", "PAYMENT_CHECKING", "CONFIRMING"]);

const EXPLAIN = {
  PENDING: "The order was accepted and Inventory is checking whether the tickets can be held.",
  HELD: "The tickets are held for you and nobody else can buy them until the timer ends. Pick a card and pay before then.",
  PAYING: "Payment is calling the fake bank.",
  PAYMENT_CHECKING: "The bank did not answer. Payment keeps asking it what happened, so this can take a while.",
  CONFIRMING: "The bank took the money and Inventory is asked to confirm the tickets.",
  CONFIRMED: "Paid. The tickets are yours.",
  PAYMENT_FAILED: "The payment did not go through, so no money moved. The tickets were released and went back on sale.",
  EXPIRED: "The hold ran out before a payment finished, so the tickets went back on sale. If a payment still succeeds after that, the money is refunded.",
  REFUND_PENDING: "The bank took the money but the tickets could not be given. A refund is on its way.",
  REFUNDED: "The bank took the money but the tickets could not be given, so the money was refunded.",
  SOLD_OUT: "The last tickets of this stand went before your order. No order was kept and no money moved.",
  FAILED: "Inventory refused the order, for example because the stand is not in this event any more. No money moved.",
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

const STORAGE_KEY = "rebut-demo-visitor";

// The same loose shape and length limit as the demo service and Order, so a typo is caught before the wait in the queue.
const EMAIL_SHAPE = /^[^@\s]+@[^@\s]+\.[^@\s]+$/;
const EMAIL_MAX = 254;

function visitorId() {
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

function newKey() {
  if (crypto.randomUUID) return crypto.randomUUID();
  return visitorId() + "-" + Date.now().toString(36) + Math.random().toString(36).slice(2, 8);
}

// The demo service wants its token cookie echoed in a header on every POST; the cookie arrives with the page itself.
function csrf() {
  const match = document.cookie.split("; ").find((part) => part.startsWith("XSRF-TOKEN="));
  return match ? decodeURIComponent(match.slice("XSRF-TOKEN=".length)) : "";
}

function realApi(id) {
  async function call(method, path, body) {
    try {
      const headers = { "X-Visitor-Id": id, "X-XSRF-TOKEN": csrf() };
      if (body) headers["Content-Type"] = "application/json";
      const response = await fetch("/api/buy" + path, { method, headers, body: body ? JSON.stringify(body) : undefined });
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
  return {
    join: () => call("POST", "/queue"),
    me: () => call("GET", "/queue"),
    order: (body) => call("POST", "/orders", body),
    get: (orderId) => call("GET", "/orders/" + orderId),
    pay: (orderId, card) => call("POST", "/orders/" + orderId + "/pay", { card }),
  };
}

function problem(res) {
  const body = res.body;
  if (body && (body.detail || body.title)) return body.detail || body.title;
  return res.status === 0 ? "The demo service did not answer." : "The demo answered " + res.status + ".";
}

function clock(ms) {
  const total = Math.max(0, Math.ceil(ms / 1000));
  return Math.floor(total / 60) + ":" + String(total % 60).padStart(2, "0");
}

function plural(n, word) {
  return n + " " + word + (n === 1 ? "" : "s");
}

function el(tag, className, value) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (value !== undefined) node.textContent = value;
  return node;
}

/**
 * @param api where the calls go; the demo service when left out
 * @param simulated true for ?fixture, where the page says nothing it shows is real
 * @param followSeconds how long after placing an order the page keeps following it, the demo service's own limit; null for no limit
 * @param onMine called with [{ categoryId, sold, held }] whenever the visitor's own tickets change
 */
export function mount({ api, simulated, maxTickets, followSeconds, onMine }) {
  const calls = api || realApi(visitorId());
  const panel = $("buy-h").closest("section");
  const steps = { choose: $("buy-choose"), queue: $("buy-queue"), order: $("buy-order") };
  const headings = { choose: null, queue: $("buy-queue-h"), order: $("buy-order-h") };
  const standsBox = $("buy-stands");
  const cardsBox = $("buy-cards");
  const qty = $("buy-qty");
  const payButton = $("pay-go");

  let max = maxTickets || 4;
  let followMs = followSeconds ? followSeconds * 1000 : null;
  let stands = [];
  let eventId = null;
  let flow = null;
  let canChoose = false;
  // Every order of this page session, so the seats stay marked after "Buy again".
  const history = [];

  if (simulated) {
    $("buy-email").disabled = true;
    $("buy-email-hint").textContent = "No email is sent on this page: nothing here reaches a mail server.";
  }
  $("buy-state").textContent = "Reading the demo's state.";

  /* Small helpers */

  const alive = (f) => flow === f;

  function say(text) {
    $("buy-live").textContent = text;
  }

  function show(step) {
    const hadFocus = panel.contains(document.activeElement);
    for (const [name, node] of Object.entries(steps)) node.hidden = name !== step;
    if (hadFocus && document.activeElement === document.body && headings[step]) headings[step].focus();
  }

  // Disabling or hiding the focused control drops focus to <body>.
  function focusLost() {
    const now = document.activeElement;
    return now === document.body || now.disabled === true || now.closest("[hidden]") !== null;
  }

  function hideAll() {
    for (const node of Object.values(steps)) node.hidden = true;
  }

  // Resolves after ms, or at once when the flow is stopped.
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

  function publishMine() {
    const mine = [];
    for (const item of history) {
      if (item.status === "CONFIRMED") mine.push({ categoryId: item.categoryId, sold: item.quantity, held: 0 });
      else if (HELD_LIKE.has(item.status)) mine.push({ categoryId: item.categoryId, sold: 0, held: item.quantity });
    }
    if (onMine) onMine(mine);
  }

  function setMessage(text, isError) {
    const node = $("buy-message");
    node.textContent = text;
    node.className = isError ? "message error" : "message";
  }

  function reset(text, isError) {
    if (flow) stopTimers(flow);
    flow = null;
    $("q-limit").textContent = "";
    $("o-limit").textContent = "";
    setMessage(text || "", isError);
    refreshChoose();
    render();
  }

  /* Choosing */

  function selected() {
    const checked = standsBox.querySelector("input:checked");
    return checked ? stands.find((s) => s.id === checked.value) : null;
  }

  function refreshChoose() {
    const stand = selected();
    qty.max = String(Math.max(1, Math.min(max, stand ? Math.max(1, stand.available) : max)));
    $("buy-qty-hint").textContent = "Up to " + max + " tickets per order." + (stand ? " " + stand.available + " left in " + stand.name + "." : "");
    const count = Number(qty.value);
    $("buy-go").textContent = Number.isInteger(count) && count >= 1
      ? "Buy " + plural(count, "ticket") + (stand ? ", " + stand.name : "") : "Buy tickets";
    $("buy-go").disabled = !stand;
  }

  function buildStands() {
    const key = stands.map((s) => s.id).join(",");
    if (standsBox.dataset.key !== key) {
      const before = selected();
      standsBox.dataset.key = key;
      standsBox.replaceChildren(standsBox.firstElementChild);
      for (const stand of stands) {
        const label = el("label", "choice");
        const input = el("input");
        input.type = "radio";
        input.name = "buy-stand";
        input.value = stand.id;
        input.addEventListener("change", refreshChoose);
        label.append(input, el("span", "", stand.name), el("span", "note"));
        label.dataset.id = stand.id;
        standsBox.appendChild(label);
      }
      const keep = before && standsBox.querySelector('input[value="' + before.id + '"]');
      if (keep) keep.checked = true;
    }
    for (const stand of stands) {
      const label = standsBox.querySelector('label[data-id="' + stand.id + '"]');
      const input = label.querySelector("input");
      const soldOut = stand.available === 0;
      input.disabled = soldOut;
      if (soldOut && input.checked) input.checked = false;
      label.classList.toggle("off", soldOut);
      label.lastElementChild.textContent = soldOut ? "sold out" : stand.available + " available";
    }
    if (!selected()) {
      const first = stands.find((s) => s.available > 0);
      if (first) standsBox.querySelector('input[value="' + first.id + '"]').checked = true;
    }
    refreshChoose();
  }

  function buildCards() {
    for (const card of CARDS) {
      const label = el("label", "choice");
      const input = el("input");
      input.type = "radio";
      input.name = "buy-card";
      input.value = card.id;
      input.checked = card.id === "ok";
      label.append(input, el("span", "", card.name), el("span", "note", card.token), el("span", "desc", card.text));
      cardsBox.appendChild(label);
    }
  }

  /* Showing the order */

  function render() {
    const f = flow;
    const hadFocus = panel.contains(document.activeElement);
    if (!f) {
      if (canChoose) show("choose");
      else hideAll();
      return;
    }
    if (f.step === "queue") {
      show("queue");
      return;
    }
    show("order");
    const status = f.status || "PENDING";
    const badge = $("o-status");
    badge.textContent = f.step === "placing" ? "PLACING" : status;
    badge.className = "state " + (status === "CONFIRMED" ? "pass" : status === "PAYMENT_FAILED" || status === "FAILED" ? "fail" : "pending");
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

    const details = [f.standName + ", " + plural(f.quantity, "ticket")];
    if (f.amount !== null && f.amount !== undefined) details.push("amount " + f.amount);
    if (f.orderId) details.push("order " + f.orderId.slice(0, 8));
    const marked = HELD_LIKE.has(status) || status === "CONFIRMED";
    $("o-details").textContent = details.join(", ") + (marked ? ". Your tickets are drawn in teal in the Tickets panel." : ".");

    $("buy-pay").hidden = !(f.step === "order" && status === "HELD" && !f.paid);
    payButton.disabled = f.paying;
    for (const input of cardsBox.querySelectorAll("input")) input.disabled = f.paying;

    const done = f.step === "done";
    $("buy-again").hidden = !done;
    $("buy-cancel").hidden = done;
    if (hadFocus && focusLost()) headings.order.focus();
  }

  function note(f, status, view) {
    f.status = status;
    if (view) {
      f.amount = view.amount;
      if (view.holdExpiresAt) {
        f.holdEnds = Date.parse(view.holdExpiresAt);
        f.skew = view.serverTime ? view.serverTime - Date.now() : 0;
      }
    }
    const item = history.find((h) => h.id === f.orderId);
    if (item) item.status = status;
    publishMine();
  }

  function finish(f, status) {
    stopTimers(f);
    f.step = "done";
    f.status = status;
    $("q-limit").textContent = "";
    $("o-limit").textContent = "";
    render();
    say("Order " + status + ". " + (EXPLAIN[status] || ""));
  }

  // The order is not final but the follow limit has passed, so the page says it stopped instead of going on silently.
  function stopFollowing(f, status) {
    stopTimers(f);
    f.step = "done";
    f.stopped = true;
    f.status = status;
    $("o-limit").textContent = "";
    render();
    say("Stopped following the order. It was " + status + ".");
  }

  function fail(f, text) {
    reset(text, true);
  }

  /* The flow: queue, order, follow, pay */

  // True once a token is in hand, or none is needed because the event has no room.
  async function queue(f) {
    let joining = true;
    while (alive(f)) {
      const res = joining ? await calls.join() : await calls.me();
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
      } else if (res.status === 409 || res.status === 400) {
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
    render();
    while (alive(f)) {
      const res = await calls.order({ categoryId: f.categoryId, quantity: f.quantity, admissionToken: f.token || undefined,
        idempotencyKey: f.key, email: f.email || undefined });
      if (!alive(f)) return "stop";
      if (res.status === 202 && res.body) {
        f.orderId = res.body.orderId;
        f.placedAt = Date.now();
        f.step = "order";
        history.push({ id: f.orderId, categoryId: f.categoryId, quantity: f.quantity, status: res.body.status || "PENDING" });
        note(f, res.body.status || "PENDING");
        $("o-limit").textContent = "";
        render();
        say("Order placed.");
        return "ordered";
      }
      if (res.status === 403 && f.token) {
        // The token ran out or was refused: back to the end of the line.
        f.step = "queue";
        f.token = "";
        $("q-place").textContent = "Your admission token was refused. Joining again at the back.";
        $("q-wait").textContent = "";
        render();
        return "requeue";
      }
      if (res.status === 409 && res.body && res.body.orderStatus === "SOLD_OUT") {
        finish(f, "SOLD_OUT");
        return "stop";
      }
      if (res.status === 429) {
        await limitedWait(f, res, $("o-limit"));
      } else if (res.status === 400 || res.status === 409 || res.status === 403 || res.status === 422) {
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
      const res = await calls.get(f.orderId);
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
        render();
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

  async function pay(f) {
    // The button goes off before the call, so a double click cannot send two payments.
    if (f.paying || f.paid) return;
    f.paying = true;
    render();
    const card = cardsBox.querySelector("input:checked").value;
    const res = await calls.pay(f.orderId, card);
    if (!alive(f)) return;
    if (res.status === 202) {
      f.paid = true;
      f.paying = false;
      say("Payment sent.");
      render();
      // Wakes the follower so the new status shows without waiting out its pause.
      clearTimeout(f.timer);
      const wake = f.wake;
      f.wake = null;
      if (wake) wake();
      return;
    }
    if (res.status === 429) {
      await limitedWait(f, res, $("o-limit"));
      if (alive(f)) {
        f.paying = false;
        render();
      }
      return;
    }
    f.paying = false;
    $("o-limit").textContent = res.status === 409 ? problem(res)
      : "The payment could not be sent (" + problem(res) + "). Trying again is safe: paying twice for one order never charges twice.";
    render();
  }

  /* Events from the page */

  $("buy-choose").addEventListener("submit", (event) => {
    event.preventDefault();
    if (flow) return;
    const stand = selected();
    const count = Number(qty.value);
    if (!stand) return setMessage("Pick a stand first.", true);
    if (!Number.isInteger(count) || count < 1 || count > max) return setMessage("Pick between 1 and " + max + " tickets.", true);
    if (count > stand.available) return setMessage("Only " + stand.available + " left in " + stand.name + ".", true);
    const email = $("buy-email").value.trim();
    if (email && (email.length > EMAIL_MAX || !EMAIL_SHAPE.test(email))) {
      return setMessage("That does not look like an email address. Use name@example.com or leave it empty.", true);
    }
    setMessage("", false);
    flow = { step: "queue", key: newKey(), categoryId: stand.id, standName: stand.name, quantity: count, eventId, token: "",
      email: email || null, paying: false, paid: false, status: null, skew: 0, placedAt: 0, stopped: false };
    $("q-place").textContent = "Joining the line";
    $("q-wait").textContent = "";
    say("Joining the waiting room.");
    render();
    journey(flow);
  });

  $("buy-pay").addEventListener("submit", (event) => {
    event.preventDefault();
    if (flow) pay(flow);
  });

  $("q-stop").addEventListener("click", () => {
    reset("You stopped waiting. The room drops your place when the page stops asking.", false);
    say("Stopped waiting.");
  });

  $("buy-cancel").addEventListener("click", () => {
    reset("You stopped following that order. It is still in the system and the three promises still check it.", false);
    say("Stopped following the order.");
  });

  $("buy-again").addEventListener("click", () => {
    reset("", false);
    qty.focus();
  });

  qty.addEventListener("input", refreshChoose);
  buildCards();

  return {
    setMaxTickets(n) {
      max = n;
      refreshChoose();
    },
    setFollowSeconds(n) {
      followMs = n ? n * 1000 : null;
    },
    update(s) {
      eventId = s.rush.eventId;
      if (s.inventory.status === "ok") stands = s.inventory.data;
      const state = $("buy-state");
      if (flow && flow.step === "queue" && flow.eventId !== eventId) {
        reset("A new rush started, so the event changed and your place in the old queue was dropped.", true);
      }
      if (flow) {
        state.textContent = "";
        return;
      }
      canChoose = false;
      if (s.rush.state === "idle") {
        state.textContent = "There is no event yet. Start a rush first. A rush with 1 buyer and 0 bots leaves nearly all the tickets to you.";
      } else if (s.inventory.status === "none") {
        state.textContent = "Reading the tickets from Inventory.";
      } else if (s.inventory.status === "unavailable" && stands.length === 0) {
        state.textContent = "Inventory is not answering (" + s.inventory.reason + "), so there is nothing to pick from yet.";
      } else {
        canChoose = true;
        state.textContent = s.rush.state === "running" ? "" : "This rush is over, but its event still sells what is left.";
        buildStands();
      }
      render();
    },
  };
}

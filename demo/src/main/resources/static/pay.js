// Rebut Pay, the simulated bank: look a payment code up, then pay it with a test card. No login, like paying a
// virtual account. With ?fixture the codes are the ones the simulated store made in this browser.
import { CARDS } from "./cards.js";
import "./account.js";
import { $, apis, clock, dateParts, el, groupCode, newKey, plural, problem, rupiah, showSimulatedNotice } from "./common.js";

const SETTLED = new Set(["CONFIRMED", "PAYMENT_FAILED", "REFUNDED", "EXPIRED", "CANCELLED", "FAILED", "SOLD_OUT"]);
const FOLLOW_MS = 1500;
const FOLLOW_LIMIT_MS = 90000;

const WORDS = {
  CONFIRMED: "This code has been paid and the tickets are issued.",
  PAYING: "This code has been paid. The bank is settling it.",
  PAYMENT_CHECKING: "This code has been paid. The bank has not answered yet, so the payment keeps asking it.",
  CONFIRMING: "This code has been paid. The tickets are being confirmed.",
  PAYMENT_FAILED: "A payment was tried and the bank refused it, so this order is closed and the tickets went back on sale.",
  REFUNDED: "This order was paid too late for the tickets, and the money was refunded.",
  REFUND_PENDING: "This order was paid too late for the tickets. A refund is on its way.",
  EXPIRED: "This payment code has expired. The tickets went back on sale.",
  CANCELLED: "This order was cancelled, so there is nothing to pay.",
  FAILED: "This order did not go through, so there is nothing to pay.",
  SOLD_OUT: "The tickets of this order sold out, so there is nothing to pay.",
};

let api = null;
let shown = null;
let attempt = null;
let ticker = 0;
let following = 0;
let skew = 0;

function say(text) {
  $("live").textContent = text;
}

function state(text, isError) {
  const node = $("pay-state");
  node.textContent = text;
  node.className = isError ? "message error" : "message";
}

function chipClass(status) {
  if (status === "CONFIRMED") return "chip ok";
  if (status === "PAYMENT_FAILED" || status === "FAILED") return "chip bad";
  return SETTLED.has(status) ? "chip" : "chip wait";
}

const digits = (text) => text.replace(/[\s-]/g, "");

// The same card glyph as the store's checkout: a card is what a test method stands for.
function cardIcon() {
  const NS = "http://www.w3.org/2000/svg";
  const svg = document.createElementNS(NS, "svg");
  for (const [k, v] of Object.entries({ viewBox: "0 0 20 20", width: "18", height: "18", "aria-hidden": "true", focusable: "false", class: "ico" })) svg.setAttribute(k, v);
  const rect = document.createElementNS(NS, "rect");
  for (const [k, v] of Object.entries({ x: 2, y: 4, width: 16, height: 12, rx: 2 })) rect.setAttribute(k, String(v));
  const path = document.createElementNS(NS, "path");
  path.setAttribute("d", "M2 8h16M5 13h4");
  svg.append(rect, path);
  return svg;
}

function buildMethods() {
  const box = $("methods");
  box.append(el("p", "test-note", "These are test cards for a fake bank. No real card number is asked for and no real money moves."));
  for (const card of CARDS) {
    const label = el("label", "method");
    const input = el("input");
    input.type = "radio";
    input.name = "card";
    input.value = card.id;
    input.checked = card.id === "ok";
    const name = el("span", "name");
    name.append(card.name, el("small", "", "Test card"));
    const icon = el("span", "card-ico");
    icon.append(cardIcon());
    label.append(input, icon, name, el("span", "desc", card.text));
    box.append(label);
  }
}

function fact(term, value) {
  const dt = el("dt", "", term);
  const dd = el("dd", "", value);
  return [dt, dd];
}

function payableNow(view) {
  return view.payable === true && view.status === "HELD";
}

function paint(view) {
  shown = view;
  skew = view.serverTime ? view.serverTime - Date.now() : 0;
  $("payment").hidden = false;
  $("pay-chip").textContent = payableNow(view) ? "WAITING FOR PAYMENT" : view.status;
  $("pay-chip").className = payableNow(view) ? "chip wait" : chipClass(view.status);
  const facts = $("pay-facts");
  facts.replaceChildren();
  const rows = [["Payment code", groupCode(view.paymentCode)]];
  if (view.eventName) rows.push(["Event", view.eventName]);
  if (view.categoryName) rows.push(["Category", view.categoryName]);
  const where = [view.venue, view.city].filter(Boolean).join(", ");
  if (where) rows.push(["Venue", where]);
  const when = dateParts(view.startsAt);
  if (when) rows.push(["Date", when.long + ", " + when.time]);
  rows.push(["Tickets", plural(view.quantity, "ticket")]);
  rows.push(["Amount", typeof view.amount === "number" ? rupiah(view.amount) : "Not known yet"]);
  const deadline = view.paymentExpiresAt ? new Date(view.paymentExpiresAt) : null;
  if (deadline && !Number.isNaN(deadline.getTime())) rows.push(["Pay before", deadline.toLocaleString("en-GB", { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit", second: "2-digit" })]);
  for (const [term, value] of rows) facts.append(...fact(term, value));

  const open = payableNow(view);
  $("pay-form").hidden = !open;
  $("pay-hold").hidden = !open;
  $("pay-note").textContent = open ? "" : view.status === "HELD" ? WORDS.EXPIRED : WORDS[view.status] || "This order is " + view.status + ".";
  $("pay-go").textContent = typeof view.amount === "number" ? "Pay " + rupiah(view.amount) : "Pay";
  clearInterval(ticker);
  if (open && deadline) {
    const tick = () => {
      const left = deadline.getTime() - (Date.now() + skew);
      $("pay-timer").textContent = clock(left);
      if (left <= 0) {
        clearInterval(ticker);
        lookUp(view.paymentCode, true);
      }
    };
    tick();
    ticker = setInterval(tick, 1000);
  }
}

async function lookUp(code, quiet) {
  const res = await api.look(code);
  if (res.status === 200 && res.body) {
    state("", false);
    paint(res.body);
    if (!quiet) {
      say(payableNow(res.body) ? "Payment found. It can be paid." : "Payment found. " + (WORDS[res.body.status] || ""));
      $("payment-h").focus();
    }
    return res.body;
  }
  $("payment").hidden = true;
  clearInterval(ticker);
  if (res.status === 404) state("No payment with this code. Check the 16 digits.", true);
  else if (res.status === 429) state("Too many tries. Wait " + plural(res.retryAfter || 2, "second") + " and try again.", true);
  else state("Rebut Pay could not look it up (" + problem(res) + "). Try again.", true);
  return null;
}

// After a payment is sent the page asks until the order settles, so the person sees the end result here too.
async function follow(code) {
  const run = ++following;
  const until = Date.now() + FOLLOW_LIMIT_MS;
  while (run === following && Date.now() < until) {
    await new Promise((resolve) => setTimeout(resolve, FOLLOW_MS));
    if (run !== following) return;
    const view = await lookUp(code, true);
    if (view && SETTLED.has(view.status)) {
      say(WORDS[view.status] || "Order " + view.status + ".");
      return;
    }
  }
}

$("code-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  const code = digits($("code").value);
  if (!/^\d{16}$/.test(code)) {
    state("A payment code has 16 digits. Check what you typed or pasted.", true);
    $("payment").hidden = true;
    $("code").focus();
    return;
  }
  following += 1;
  attempt = null;
  $("pay-result").textContent = "";
  $("code-go").disabled = true;
  state("Looking the code up.", false);
  await lookUp(code, false);
  $("code-go").disabled = false;
});

$("pay-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  if (!shown || !payableNow(shown)) return;
  const result = $("pay-result");
  // One key per click: a retry after a lost answer reuses it, so the code cannot be charged twice.
  if (!attempt) attempt = newKey();
  $("pay-go").disabled = true;
  result.className = "message";
  result.textContent = "Paying.";
  const card = $("methods").querySelector("input:checked").value;
  const res = await api.pay(shown.paymentCode, card, attempt);
  if (res.status === 202) {
    attempt = null;
    result.textContent = "Payment sent. Rebut Pay is waiting for the bank.";
    say("Payment sent.");
    $("pay-form").hidden = true;
    $("pay-hold").hidden = true;
    clearInterval(ticker);
    $("pay-chip").textContent = "PAYING";
    $("pay-chip").className = "chip wait";
    follow(shown.paymentCode);
    return;
  }
  $("pay-go").disabled = false;
  result.className = "message error";
  if (res.status === 410) {
    attempt = null;
    result.textContent = problem(res);
    say(problem(res));
    await lookUp(shown.paymentCode, true);
  } else if (res.status === 404) {
    attempt = null;
    result.textContent = "No payment with this code.";
  } else if (res.status === 429) {
    result.textContent = "Too many tries. Wait " + plural(res.retryAfter || 2, "second") + " and press Pay again.";
  } else {
    result.textContent = "The payment could not be sent (" + problem(res) + "). Press Pay again: the same click is never charged twice.";
  }
});

async function start() {
  showSimulatedNotice();
  buildMethods();
  api = (await apis()).pay;
  const given = new URLSearchParams(location.search).get("code");
  if (given) {
    $("code").value = groupCode(digits(given));
    $("code-form").requestSubmit();
  }
}

start();

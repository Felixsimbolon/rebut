// My tickets, the resale offers on an event page, and buying one of them. store.js owns the routes and the event list and
// hands over what this needs; the calls go to the demo service, or with ?fixture to fixture-store.js.
import { $, clock, el, focusLost, instant, newKey, plural, problem, rupiah } from "./common.js";
import { demoBars, poster } from "./poster.js";

const POLL_MS = 1000;
const FINAL = new Set(["COMPLETED", "PAYMENT_FAILED", "REFUNDED"]);
// How many of the newest resale purchases My tickets lists.
const RECENT_PURCHASES = 5;

const EXPLAIN = {
  RESERVED: "The listing is held for you until the timer ends. Pay with a test card before then.",
  PAYING: "Payment is calling the fake bank.",
  PAYMENT_CHECKING: "The bank did not answer. Payment keeps asking it what happened, so this can take a while.",
  TRANSFERRING: "The bank took the money and the ticket is being moved to you.",
  PAYOUT_PENDING: "The ticket is yours. The seller is being paid now.",
  COMPLETED: "The ticket is yours and the seller has been paid.",
  PAYMENT_FAILED: "The payment did not go through, so no money moved. The listing went back on sale.",
  EXPIRED: "The reservation ran out before a payment finished, so the listing went back on sale. If a payment still succeeds, you get the ticket if it is still on sale; otherwise the money is refunded.",
  REFUND_PENDING: "The bank took the money but the ticket could not be given. A refund is on its way.",
  REFUNDED: "The bank took the money but the ticket could not be given, so the money was refunded.",
};

const chipOf = (status) => status === "COMPLETED" || status === "ACTIVE" ? "chip ok"
  : status === "PAYMENT_FAILED" ? "chip bad" : status === "REFUNDED" || status === "EXPIRED" ? "chip" : "chip wait";

const time = (ms) => new Date(ms).toLocaleTimeString("en-GB", { hour: "2-digit", minute: "2-digit" });
const dayAndTime = (iso) => {
  const date = instant(iso);
  return date ? date.toLocaleString("en-GB", { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" }) : "";
};

let store = null;
let tickets = [];
let purchases = [];
let listKey = "";
// Claim codes made in this page, kept in memory only: the server never shows a code a second time.
const codes = new Map();
const messages = new Map();
let selling = null;
// The category names of an event, looked up once.
const categoryNames = new Map();
let offers = [];
let offersEvent = null;
let offersKey = "";
let ownListings = new Set();
const reserveKeys = new Map();
let watch = null;

/* Names and event facts for ids */

async function learnNames(eventIds) {
  for (const eventId of new Set(eventIds)) {
    if (!eventId || categoryNames.has(eventId)) continue;
    const res = await store.api().categories(eventId);
    if (res.status === 200 && Array.isArray(res.body)) categoryNames.set(eventId, new Map(res.body.map((c) => [c.id, c.name])));
  }
}

const categoryName = (eventId, categoryId) => categoryNames.get(eventId)?.get(categoryId) || "Category " + String(categoryId).slice(0, 8);
const eventName = (eventId) => store.eventById(eventId)?.name || "Event";

/* Refusals */

function words(res) {
  if (res.status === 401) store.recheck();
  if (res.status === 429) return "The gateway is limiting this browser tab (429). Try again in " + plural(res.retryAfter || 2, "second") + ".";
  return problem(res);
}

/* My tickets */

function message(id, text, isError) {
  messages.set(id, { text, isError });
}

function claimMessage(text, isError) {
  const node = $("claim-message");
  node.textContent = text;
  node.className = isError ? "message error" : "message";
}

export async function showTickets(code) {
  if (code) $("claim-code").value = code;
  const state = $("tickets-state");
  state.classList.remove("error");
  if (!store.account().authenticated) {
    forgetTickets();
    state.textContent = "";
    return;
  }
  await loadTickets();
}

async function loadTickets() {
  const state = $("tickets-state");
  const [mine, bought] = await Promise.all([store.api().tickets(), store.api().resales()]);
  if (mine.status === 401) {
    store.recheck();
    return;
  }
  if (mine.status !== 200 || !Array.isArray(mine.body)) {
    state.textContent = "Could not load your tickets (" + problem(mine) + "). Try Refresh.";
    state.classList.add("error");
    return;
  }
  tickets = mine.body;
  if (bought.status === 200 && Array.isArray(bought.body)) purchases = bought.body;
  await store.ensureEvents();
  await learnNames([...tickets.map((t) => t.eventId), ...purchases.map((p) => p.eventId)]);
  state.classList.remove("error");
  state.textContent = tickets.length === 0 ? "No tickets yet." : plural(tickets.length, "ticket") + ".";
  renderTickets();
}

function renderTickets() {
  const key = JSON.stringify([tickets, purchases, [...messages], [...codes], selling && selling.id]);
  if (key === listKey) return;
  listKey = key;
  const view = $("view-tickets");
  const focused = view.contains(document.activeElement) ? document.activeElement.dataset.focusKey : null;
  renderPurchases();
  const list = $("ticket-list");
  list.replaceChildren();
  if (tickets.length === 0) {
    const li = el("li", "empty");
    li.append(el("p", "big", "You have no tickets yet"),
      el("p", "muted", "A ticket appears here once an order is confirmed, when someone sends you one, or when you buy one on resale."));
    const browse = el("a", "btn", "Browse events");
    browse.href = "#events";
    li.append(browse);
    list.append(li);
  } else {
    for (const ticket of tickets) list.append(ticketCard(ticket));
  }
  if (focused) {
    const again = view.querySelector('[data-focus-key="' + focused + '"]') || $("tickets-h");
    again.focus();
  }
}

function renderPurchases() {
  const box = $("purchase-box");
  const list = $("purchase-list");
  box.hidden = purchases.length === 0;
  list.replaceChildren();
  for (const purchase of purchases.slice(0, RECENT_PURCHASES)) {
    const li = el("li", "offer");
    const what = el("div");
    what.append(el("span", chipOf(purchase.status), purchase.status),
      el("p", "offer-name", eventName(purchase.eventId) + ", " + seatOrCategory(purchase)),
      el("p", "muted", rupiah(purchase.amount)));
    const open = el("a", "btn quiet small", purchase.status === "RESERVED" ? "Pay" : "Open");
    open.href = "#resale/" + purchase.resaleId;
    open.dataset.focusKey = "purchase-" + purchase.resaleId;
    open.setAttribute("aria-label", open.textContent + " resale purchase for " + eventName(purchase.eventId));
    li.append(what, open);
    list.append(li);
  }
}

function seatOrCategory(item) {
  return categoryName(item.eventId, item.categoryId) + (item.seat ? ", seat " + item.seat : "");
}

function button(text, className, focusKey, onClick) {
  const node = el("button", className, text);
  node.type = "button";
  node.dataset.focusKey = focusKey;
  node.addEventListener("click", onClick);
  return node;
}

function ticketCard(ticket) {
  const id = ticket.ticketId;
  const name = eventName(ticket.eventId);
  const event = store.eventById(ticket.eventId);
  const root = el("li", "eticket");
  root.dataset.ticket = id;
  const main = el("div", "et-main");
  const top = el("div", "et-top");
  const box = el("div", "poster-box");
  box.append(poster(name));
  const text = el("div");
  text.append(el("span", chipOf(ticket.status), ticket.status));
  const title = el("h3");
  if (ticket.eventId) {
    const link = el("a", "", name);
    link.href = "#event/" + ticket.eventId;
    title.append(link);
  } else {
    title.textContent = name;
  }
  text.append(title, el("p", "muted", seatOrCategory(ticket)));
  top.append(box, text);
  main.append(top);
  const details = el("dl", "et-details");
  const add = (term, value) => details.append(el("dt", "", term), el("dd", "", value));
  if (event) {
    add("Date", store.whenText(event, true));
    add("Venue", store.venueText(event));
  }
  add("Face value", rupiah(ticket.faceValue));
  add("Ticket", id.slice(0, 8));
  main.append(details);
  main.append(ticketActions(ticket, name));
  const said = messages.get(id);
  const note = el("p", said && said.isError ? "message error" : "message", said ? said.text : "");
  note.setAttribute("role", "status");
  main.append(note);
  const stub = el("div", "et-stub");
  if (ticket.status === "ACTIVE") stub.append(demoBars(id), el("p", "fine", "Demo code. Not a real ticket and not scannable."));
  else stub.append(el("p", "fine", ticket.status === "LISTED" ? "On resale." : "Waiting to be claimed."));
  root.append(main, stub);
  return root;
}

function ticketActions(ticket, name) {
  const id = ticket.ticketId;
  const wrap = el("div", "ticket-actions");
  const of = " for " + name + (ticket.seat ? ", seat " + ticket.seat : "");
  if (ticket.status === "ACTIVE") {
    if (selling && selling.id === id) {
      wrap.append(sellForm(ticket));
      return wrap;
    }
    const row = el("div", "row");
    const send = button("Send to someone", "btn quiet small", "send-" + id, () => act(id, "Making a claim code.", async () => {
      const res = await store.api().transfer(id);
      if (res.status !== 201) return words(res);
      codes.set(id, res.body.claimCode);
      store.say("Claim code made.");
      return null;
    }));
    send.setAttribute("aria-label", "Send the ticket" + of + " to someone");
    row.append(send);
    if (ticket.eventId) {
      const sell = button("Sell", "btn quiet small", "sell-" + id, () => {
        selling = { id, value: String(ticket.maxResalePrice) };
        messages.delete(id);
        renderTickets();
        $("price-" + id).focus();
      });
      sell.setAttribute("aria-label", "Sell the ticket" + of);
      row.append(sell);
    }
    wrap.append(row);
  } else if (ticket.status === "TRANSFER_PENDING") {
    wrap.append(el("p", "", "Waiting to be claimed until " + dayAndTime(ticket.claimExpiresAt) + ". Until then the ticket is still yours."));
    const code = codes.get(id);
    if (code) wrap.append(claimBox(id, code));
    else wrap.append(el("p", "muted", "The claim code is shown only once. To get a new one, cancel this and send the ticket again."));
    const row = el("div", "row");
    row.append(button("Cancel the transfer", "btn danger small", "cancel-" + id, () => act(id, "Cancelling.", async () => {
      const res = await store.api().cancelTransfer(id);
      if (res.status !== 200) return words(res);
      codes.delete(id);
      store.say("Transfer cancelled.");
      return null;
    })));
    wrap.append(row);
  } else if (ticket.listing) {
    wrap.append(el("p", "", "For sale at " + rupiah(ticket.listing.price) + ". You are paid once a buyer has paid and the ticket is theirs."));
    if (ticket.listing.reserved) {
      wrap.append(el("p", "muted", "A buyer is paying for it now, so it cannot be cancelled."));
    } else {
      const row = el("div", "row");
      row.append(button("Cancel the listing", "btn danger small", "unlist-" + id, () => act(id, "Cancelling.", async () => {
        const res = await store.api().cancelListing(id);
        if (res.status !== 200) return words(res);
        store.say("Listing cancelled.");
        return null;
      })));
      wrap.append(row);
    }
  }
  return wrap;
}

function claimBox(id, code) {
  const box = el("div", "claim-box");
  const link = location.origin + location.pathname + location.search + "#claim/" + code;
  box.append(el("p", "", "Send this to the person the ticket is for. They log in and claim it."));
  const shown = el("p", "claim-code", code);
  const label = el("label", "", "Claim link");
  const field = el("input");
  field.type = "text";
  field.readOnly = true;
  field.value = link;
  field.id = "link-" + id;
  label.htmlFor = field.id;
  field.dataset.focusKey = "link-" + id;
  const copy = button("Copy link", "btn quiet small", "copy-" + id, async () => {
    let copied = true;
    try {
      await navigator.clipboard.writeText(link);
    } catch (e) {
      copied = false;
    }
    message(id, copied ? "Link copied." : "Could not copy. The link is selected, copy it by hand.", !copied);
    renderTickets();
    if (!copied) $("link-" + id)?.select();
  });
  box.append(shown, label, field, copy);
  return box;
}

function sellForm(ticket) {
  const id = ticket.ticketId;
  const form = el("form", "sell-form");
  form.noValidate = true;
  const label = el("label", "", "Your price in rupiah");
  const input = el("input");
  input.type = "number";
  input.min = "1";
  input.max = String(ticket.maxResalePrice);
  input.step = "1";
  input.inputMode = "numeric";
  input.id = "price-" + id;
  input.value = selling.value;
  input.dataset.focusKey = "price-" + id;
  label.htmlFor = input.id;
  const hint = el("p", "hint", "At most " + rupiah(ticket.maxResalePrice) + ", the resale cap for this ticket. The face value is "
    + rupiah(ticket.faceValue) + ".");
  hint.id = "cap-" + id;
  input.setAttribute("aria-describedby", hint.id);
  input.addEventListener("input", () => {
    selling.value = input.value;
  });
  const row = el("div", "row");
  const submit = el("button", "btn accent small", "Put it up for sale");
  submit.type = "submit";
  submit.dataset.focusKey = "list-" + id;
  row.append(submit, button("Keep it", "btn quiet small", "keep-" + id, () => {
    selling = null;
    messages.delete(id);
    renderTickets();
  }));
  form.addEventListener("submit", (event) => {
    event.preventDefault();
    const price = Number(input.value);
    if (!Number.isInteger(price) || price < 1 || price > ticket.maxResalePrice) {
      message(id, "Enter a whole price from " + rupiah(1) + " to " + rupiah(ticket.maxResalePrice) + ".", true);
      renderTickets();
      return;
    }
    act(id, "Listing.", async () => {
      const res = await store.api().list(id, price);
      if (res.status !== 201) return words(res);
      selling = null;
      store.say("Listed for resale.");
      return null;
    });
  });
  form.append(label, input, hint, row);
  return form;
}

// One action on a ticket: the card says what is happening, then the list is read again. The call returns the refusal's
// words, or nothing when it worked.
async function act(id, doing, call) {
  if (messages.get(id)?.busy) return;
  messages.set(id, { text: doing, isError: false, busy: true });
  renderTickets();
  const refused = await call();
  if (refused) message(id, refused, true);
  else messages.delete(id);
  await loadTickets();
  renderTickets();
  if (focusLost() && !$("view-tickets").hidden) $("tickets-h").focus();
}

$("claim-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  const code = $("claim-code").value.trim();
  if (!code) {
    claimMessage("Enter the claim code you were sent.", true);
    $("claim-code").focus();
    return;
  }
  if (!store.account().authenticated) {
    claimMessage("Log in or sign up first. Then claim the ticket.", true);
    $("tickets-login").focus();
    return;
  }
  $("claim-go").disabled = true;
  claimMessage("Claiming.", false);
  const res = await store.api().claim(code);
  $("claim-go").disabled = false;
  if (res.status !== 200) {
    claimMessage(words(res), true);
    return;
  }
  $("claim-code").value = "";
  claimMessage("That ticket is yours now.", false);
  if (location.hash.startsWith("#claim/")) history.replaceState(null, "", location.pathname + location.search + "#tickets");
  await loadTickets();
});

$("tickets-refresh").addEventListener("click", () => showTickets());

/** Drops everything that belongs to one account, for a log out. */
export function forgetTickets() {
  tickets = [];
  purchases = [];
  listKey = "";
  codes.clear();
  messages.clear();
  selling = null;
  ownListings = new Set();
  offersKey = "";
  reserveKeys.clear();
  $("ticket-list").replaceChildren();
  $("purchase-box").hidden = true;
  $("claim-code").value = "";
  claimMessage("", false);
}

/* Resale offers on an event page */

export async function showOffers(eventId) {
  if (offersEvent !== eventId) {
    offersEvent = eventId;
    offers = [];
    offersKey = "";
    $("resale-box").hidden = true;
    $("resale-list").replaceChildren();
    offerMessage("", false);
  }
  const res = await store.api().listings(eventId);
  if (offersEvent !== eventId || res.status !== 200 || !Array.isArray(res.body)) return;
  offers = res.body;
  ownListings = new Set();
  if (offers.length && store.account().authenticated) {
    const mine = await store.api().tickets();
    if (mine.status === 200 && Array.isArray(mine.body)) {
      ownListings = new Set(mine.body.filter((t) => t.listing).map((t) => t.listing.listingId));
    }
  }
  await learnNames(offers.length ? [eventId] : []);
  if (offersEvent === eventId) renderOffers();
}

function offerMessage(text, isError) {
  const node = $("resale-message");
  node.textContent = text;
  node.className = isError ? "message error" : "message";
}

function renderOffers() {
  const key = JSON.stringify([offers, [...ownListings]]);
  if (key === offersKey) return;
  offersKey = key;
  const box = $("resale-box");
  const list = $("resale-list");
  const focused = box.contains(document.activeElement) ? document.activeElement.dataset.focusKey : null;
  // A message about the last click keeps the section open even after its offer is gone.
  box.hidden = offers.length === 0 && !$("resale-message").textContent;
  list.replaceChildren();
  for (const offer of offers) {
    const li = el("li", "offer");
    const what = el("div");
    const where = categoryName(offersEvent, offer.categoryId) + (offer.seat ? ", seat " + offer.seat : "");
    what.append(el("p", "offer-name", where), el("p", "muted", "Face value " + rupiah(offer.faceValue)));
    li.append(what, el("span", "price", rupiah(offer.price)));
    if (ownListings.has(offer.listingId)) {
      li.append(el("span", "chip", "Your listing"));
    } else {
      const buy = button("Buy", "btn quiet small", "offer-" + offer.listingId, () => reserve(offer, buy));
      buy.setAttribute("aria-label", "Buy the resale ticket " + where + " for " + rupiah(offer.price));
      li.append(buy);
    }
    list.append(li);
  }
  if (focused) box.querySelector('[data-focus-key="' + focused + '"]')?.focus();
}

async function reserve(offer, clicked) {
  if (!store.account().authenticated) {
    offerMessage("Log in or sign up first. Then you can buy.", true);
    $("gate-login").focus();
    return;
  }
  clicked.disabled = true;
  offerMessage("Holding the ticket for you.", false);
  // A retry after a lost answer uses the same key, so one click never makes two reservations.
  const key = reserveKeys.get(offer.listingId) || newKey();
  reserveKeys.set(offer.listingId, key);
  const res = await store.api().reserve(offer.listingId, key);
  clicked.disabled = false;
  if (res.status === 201 || res.status === 200) {
    reserveKeys.delete(offer.listingId);
    offerMessage("", false);
    store.go("#resale/" + res.body.resaleId);
    return;
  }
  if (res.status !== 0 && res.status !== 429 && res.status < 500) reserveKeys.delete(offer.listingId);
  offerMessage(words(res), true);
  offersKey = "";
  await showOffers(offersEvent);
}

/* One resale purchase: pay it and follow it to its end */

export async function showResale(resaleId) {
  stopResale();
  const w = { id: resaleId, view: null, skew: 0, paid: false, paying: false, timer: 0, tick: 0 };
  watch = w;
  $("r-message").textContent = "";
  $("r-status").textContent = "";
  $("r-panel").hidden = true;
  if (!store.account().authenticated) {
    $("r-state").textContent = "";
    return;
  }
  $("r-state").textContent = "Loading the purchase.";
  await lookAtResale(w);
}

export function stopResale() {
  if (!watch) return;
  clearTimeout(watch.timer);
  clearInterval(watch.tick);
  watch = null;
}

async function lookAtResale(w) {
  clearTimeout(w.timer);
  const res = await store.api().resale(w.id);
  if (watch !== w) return;
  if (res.status === 200 && res.body) {
    w.view = res.body;
    if (res.body.serverTime) w.skew = res.body.serverTime - Date.now();
    await store.ensureEvents();
    await learnNames([res.body.eventId]);
    if (watch !== w) return;
    $("r-state").textContent = "";
    renderResale(w);
    if (FINAL.has(res.body.status)) return;
    // An expired reservation that was never paid stays as it is; only a payment in flight can still change it.
    if (res.body.status === "EXPIRED" && !w.paid) return;
  } else if (res.status === 401) {
    store.recheck();
    return;
  } else if (res.status === 404) {
    $("r-state").textContent = "There is no such purchase on your account.";
    return;
  } else {
    $("r-state").textContent = "Could not read the purchase (" + problem(res) + "). The page tries again in a moment.";
  }
  w.timer = setTimeout(() => lookAtResale(w), res.status === 429 ? (res.retryAfter || 2) * 1000 : POLL_MS);
}

function renderResale(w) {
  const view = w.view;
  const hadFocus = $("view-resale").contains(document.activeElement);
  $("r-panel").hidden = false;
  const status = view.status;
  // The status line is read out, so it is only rewritten when the status changes.
  if ($("r-status").textContent !== status) {
    $("r-status").textContent = status;
    $("r-status").className = chipOf(status);
    $("r-explain").textContent = EXPLAIN[status] || "The purchase is " + status + ".";
    store.say("Purchase " + status + ". " + $("r-explain").textContent);
  }
  $("r-event").textContent = eventName(view.eventId);
  $("r-ticket").textContent = seatOrCategory(view);
  $("r-price").textContent = rupiah(view.amount);
  const reserved = status === "RESERVED";
  $("r-hold").hidden = !reserved;
  clearInterval(w.tick);
  if (reserved) {
    const ends = Date.parse(view.reservedUntil);
    const tick = () => {
      $("r-timer").textContent = clock(ends - (Date.now() + w.skew));
    };
    tick();
    w.tick = setInterval(tick, 1000);
    $("r-until").textContent = "(" + time(ends - w.skew) + ")";
  }
  $("r-pay").hidden = !reserved || w.paid;
  $("r-pay-go").textContent = "Pay " + rupiah(view.amount) + " with this test card";
  $("r-pay-go").disabled = w.paying;
  $("r-mine").hidden = status !== "COMPLETED" && status !== "PAYOUT_PENDING";
  $("r-back").hidden = !["PAYMENT_FAILED", "EXPIRED", "REFUNDED"].includes(status);
  $("r-back").href = "#event/" + view.eventId;
  if (hadFocus && focusLost()) $("r-status-line").focus();
}

$("r-pay").addEventListener("submit", async (event) => {
  event.preventDefault();
  const w = watch;
  if (!w || !w.view || w.paying || w.paid) return;
  w.paying = true;
  renderResale(w);
  const card = $("r-cards").querySelector("input:checked").value;
  const res = await store.api().payResale(w.id, card);
  if (watch !== w) return;
  w.paying = false;
  const note = $("r-message");
  if (res.status === 202) {
    w.paid = true;
    note.textContent = "";
    w.view = { ...w.view, ...res.body };
    renderResale(w);
  } else {
    note.textContent = words(res);
    renderResale(w);
  }
  lookAtResale(w);
});

/** Called by store.js once, before the first route. */
export function setUpTickets(shared) {
  store = shared;
}

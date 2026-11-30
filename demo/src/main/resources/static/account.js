// Who is logged in, shared by every page: the cached answer, log in, sign up, log out, and the account area of the top bar.
// With ?fixture the accounts are the browser's own (fixture-store.js) and every page says so.
import { call, simulated } from "./common.js";

const ANON = { authenticated: false };
const listeners = new Set();
let current = null;

const real = {
  me: () => call("GET", "/api/me"),
  signUp: (body) => call("POST", "/api/signup", body),
  logIn: (body) => call("POST", "/api/login", body),
  logOut: () => call("POST", "/api/logout"),
};

async function backend() {
  return simulated ? (await import("./fixture-store.js")).accountApi() : real;
}

async function load() {
  const res = await (await backend()).me();
  return res.status === 200 && res.body && res.body.authenticated ? res.body : ANON;
}

/** The logged-in account as {authenticated, username, email, role}. One call per page, then the cached answer. */
export function session() {
  if (!current) current = load();
  return current;
}

/** Asks again, for a page that just saw a 401: the session may have ended on the server. */
export async function refresh() {
  current = null;
  const me = await session();
  announce(me);
  return me;
}

/** Called with the new session whenever somebody logs in or out on this page. */
export function onSession(listener) {
  listeners.add(listener);
}

function announce(me) {
  paintHeader(me);
  for (const listener of listeners) listener(me);
}

function adopt(me) {
  current = Promise.resolve(me);
  announce(me);
}

export async function signUp(username, password, email) {
  const res = await (await backend()).signUp({ username, password, email: email || null });
  if (res.status === 201) adopt(res.body);
  return res;
}

export async function logIn(username, password) {
  const res = await (await backend()).logIn({ username, password });
  if (res.status === 200) adopt(res.body);
  return res;
}

export async function logOut() {
  const res = await (await backend()).logOut();
  if (res.status === 204 || res.status === 200) adopt(ANON);
  return res;
}

/** A link that stays in the simulated visit. */
export function withSearch(href) {
  if (!location.search) return href;
  const hash = href.indexOf("#");
  const base = hash === -1 ? href : href.slice(0, hash);
  return base + (base.includes("?") ? "&" + location.search.slice(1) : location.search) + (hash === -1 ? "" : href.slice(hash));
}

function link(text, href, className) {
  const a = document.createElement("a");
  a.href = withSearch(href);
  a.textContent = text;
  if (className) a.className = className;
  return a;
}

function paintHeader(me) {
  const box = document.getElementById("rb-account");
  if (!box) return;
  box.replaceChildren();
  if (me.authenticated) {
    const name = document.createElement("span");
    name.className = "rb-user";
    name.textContent = me.username;
    name.title = me.role === "ADMIN" ? me.username + " (admin)" : me.username;
    const label = document.createElement("span");
    label.className = "sr-only";
    label.textContent = me.role === "ADMIN" ? "Logged in as admin " : "Logged in as ";
    const out = document.createElement("button");
    out.type = "button";
    out.className = "rb-logout";
    out.textContent = "Log out";
    out.addEventListener("click", async () => {
      out.disabled = true;
      await logOut();
      out.disabled = false;
    });
    name.prepend(label);
    box.append(name, out);
  } else {
    box.append(link("Log in", "login.html"), link("Sign up", "signup.html", "rb-signup"));
  }
}

session().then(paintHeader);

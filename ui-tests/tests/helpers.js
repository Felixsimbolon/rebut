const { expect } = require("@playwright/test");

const stack = process.env.UI_MODE === "stack";
const ADMIN_USER = process.env.ADMIN_USER || "admin";
const ADMIN_PASSWORD = process.env.ADMIN_PASSWORD || "admin-local-pw";
// The seeded fixture event without a waiting room, so a buy goes straight to ordering.
const EVENT_NAME = process.env.EVENT_NAME || "Orchestra of the Seven Hills";

/** A page path with ?fixture added in the default mode, so the page runs on its in-browser simulation. */
function url(path) {
  if (stack) return path;
  const hash = path.indexOf("#");
  const base = hash === -1 ? path : path.slice(0, hash);
  const tail = hash === -1 ? "" : path.slice(hash);
  return base + (base.includes("?") ? "&" : "?") + "fixture" + tail;
}

/** Unique per run, because the stack keeps accounts between runs and usernames must be new. */
function newUser() {
  const id = Date.now().toString(36) + Math.random().toString(36).slice(2, 6);
  return { username: "ui-" + id, password: "pw-" + id + "-ok" };
}

// The header shows Log out before the page redirects, and a goto during that redirect aborts it.
async function leaveAuthPage(page) {
  await page.waitForURL((u) => !/\/(signup|login)\.html$/.test(u.pathname));
}

async function signUp(page, { username, password }) {
  await page.goto(url("/signup.html"));
  await page.getByLabel("Username").fill(username);
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Create account" }).click();
  await leaveAuthPage(page);
  await expect(page.getByRole("button", { name: "Log out" })).toBeVisible();
}

async function logIn(page, { username, password }) {
  await page.goto(url("/login.html"));
  await page.getByLabel("Username").fill(username);
  await page.getByLabel("Password", { exact: true }).fill(password);
  await page.getByRole("button", { name: "Log in", exact: true }).click();
  await leaveAuthPage(page);
  await expect(page.getByRole("button", { name: "Log out" })).toBeVisible();
}

/** Opens the store event page of the event the buy tests use. */
async function openEvent(page) {
  await page.goto(url("/"));
  const link = stack && !process.env.EVENT_NAME
    ? page.locator("#event-list .ecard").filter({ hasText: "From" }).first().getByRole("link")
    : page.getByRole("link", { name: EVENT_NAME });
  await link.click();
  await expect(page.locator("#view-event")).toBeVisible();
}

module.exports = { stack, url, newUser, signUp, logIn, openEvent, ADMIN_USER, ADMIN_PASSWORD, EVENT_NAME };

const { test, expect } = require("@playwright/test");
const { logIn, newUser, signUp, url, ADMIN_USER, ADMIN_PASSWORD } = require("./helpers");

test("admin logs in and creates an event that the store then lists", async ({ page }) => {
  await logIn(page, { username: ADMIN_USER, password: ADMIN_PASSWORD });
  await page.goto(url("/admin.html"));
  await expect(page.getByRole("heading", { name: "Create an event" })).toBeVisible();
  // The form shows before admin.js has loaded its API, and a submit in that gap is lost (see TESTING.md, bugs).
  // The event list, or the message that there are no events, is filled only after the API loads, so it marks the
  // page as ready. A fresh stack has no events.
  await expect(page.locator("#event-list li").first().or(page.getByText("There are no events yet."))).toBeVisible();

  const name = "UI Test Event " + Date.now().toString(36);
  await page.locator("#new-event").fill(name);
  await page.getByRole("button", { name: "Create event" }).click();
  await expect(page.locator("#event-list")).toContainText(name);

  await page.goto(url("/"));
  await expect(page.getByRole("link", { name })).toBeVisible();
});

test("a normal account is told it is not an admin", async ({ page }) => {
  await signUp(page, newUser());
  await page.goto(url("/admin.html"));
  await expect(page.getByRole("heading", { name: "This account is not an admin" })).toBeVisible();
});

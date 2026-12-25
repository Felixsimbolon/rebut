const { test, expect } = require("@playwright/test");
const { stack, newUser, signUp, logIn, url, openEvent, EVENT_NAME } = require("./helpers");

// The fixture's timings and its seeded resale offer are made up; a stack run has neither.
test.skip(stack, "needs the simulated store");

async function buyOne(page) {
  await openEvent(page);
  await page.getByRole("button", { name: "Buy 1 ticket", exact: true }).click();
  await expect(page.locator("#o-status")).toHaveText("HELD");
  await page.getByRole("button", { name: /with this test card$/ }).click();
  await expect(page.locator("#o-status")).toHaveText("CONFIRMED");
}

async function logOut(page) {
  await page.getByRole("button", { name: "Log out" }).click();
  await expect(page.getByRole("button", { name: "Log out" })).toHaveCount(0);
}

const myTickets = (page) => page.locator("#ticket-list li.eticket");

test("a ticket is sent with a claim link and changes owner once", async ({ page }) => {
  const sender = newUser();
  const friend = newUser();
  await signUp(page, friend);
  await logOut(page);
  await signUp(page, sender);
  await buyOne(page);

  await page.getByRole("link", { name: "Open My tickets" }).click();
  await expect(myTickets(page)).toHaveCount(1);
  await page.getByRole("button", { name: /^Send the ticket for / }).click();
  await expect(myTickets(page)).toContainText("TRANSFER_PENDING");
  const link = await page.getByLabel("Claim link").inputValue();
  expect(link).toMatch(/#claim\/[A-Z0-9]{4}(-[A-Z0-9]{4}){3}$/);

  await logOut(page);
  await logIn(page, friend);
  await page.goto(link);
  await expect(page.getByLabel("Claim code of a ticket someone sent you")).toHaveValue(link.split("#claim/")[1]);
  await page.getByRole("button", { name: "Claim ticket" }).click();
  await expect(page.locator("#claim-message")).toHaveText("That ticket is yours now.");
  await expect(myTickets(page)).toHaveCount(1);
  await expect(myTickets(page)).toContainText(EVENT_NAME);

  // The code is spent, and the sender no longer has the ticket.
  await page.getByLabel("Claim code of a ticket someone sent you").fill(link.split("#claim/")[1]);
  await page.getByRole("button", { name: "Claim ticket" }).click();
  await expect(page.locator("#claim-message")).toContainText("does not work");
  await logOut(page);
  await logIn(page, sender);
  await page.goto(url("/#tickets"));
  await expect(page.locator("#tickets-state")).toHaveText("No tickets yet.");
});

test("a ticket is listed under the cap, bought by another account and paid", async ({ page }) => {
  const seller = newUser();
  const buyer = newUser();
  await signUp(page, buyer);
  await logOut(page);
  await signUp(page, seller);
  await buyOne(page);
  await page.getByRole("link", { name: "Open My tickets" }).click();

  await page.getByRole("button", { name: /^Sell the ticket for / }).click();
  const price = page.getByLabel("Your price in rupiah");
  const cap = Number(await price.getAttribute("max"));
  await expect(page.locator("#ticket-list .sell-form .hint")).toContainText("the resale cap");
  await price.fill(String(cap + 1));
  await page.getByRole("button", { name: "Put it up for sale" }).click();
  await expect(myTickets(page)).toContainText("Enter a whole price");
  await price.fill("12345");
  await page.getByRole("button", { name: "Put it up for sale" }).click();
  await expect(myTickets(page)).toContainText("LISTED");

  await logOut(page);
  await logIn(page, buyer);
  await openEvent(page);
  await page.getByRole("button", { name: /^Buy the resale ticket .* for Rp\s12\.345$/ }).click();
  await expect(page.locator("#r-status")).toHaveText("RESERVED");
  await page.getByRole("button", { name: /with this test card$/ }).click();
  await expect(page.locator("#r-status")).toHaveText("COMPLETED");
  await page.getByRole("link", { name: "See it in My tickets" }).click();
  await expect(myTickets(page)).toHaveCount(1);
  await expect(myTickets(page)).toContainText("ACTIVE");

  await logOut(page);
  await logIn(page, seller);
  await page.goto(url("/#tickets"));
  await expect(page.locator("#tickets-state")).toHaveText("No tickets yet.");
});

test("a declined resale payment leaves the listing on sale", async ({ page }) => {
  await signUp(page, newUser());
  await openEvent(page);
  await page.getByRole("button", { name: /^Buy the resale ticket / }).click();
  await page.getByRole("radio", { name: /^Declined/ }).check();
  await page.getByRole("button", { name: /with this test card$/ }).click();
  await expect(page.locator("#r-status")).toHaveText("PAYMENT_FAILED");
  await page.getByRole("link", { name: "Back to the event" }).click();
  await expect(page.getByRole("button", { name: /^Buy the resale ticket / })).toBeVisible();
});

test("resale offers, My tickets and a claim link fit a 375px screen", async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 800 });
  const overflow = () => page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  await openEvent(page);
  await expect(page.locator("#resale-list li")).toHaveCount(1);
  expect(await overflow()).toBeLessThanOrEqual(0);

  await signUp(page, newUser());
  await buyOne(page);
  await page.getByRole("link", { name: "Open My tickets" }).click();
  await page.getByRole("button", { name: /^Send the ticket for / }).click();
  await expect(page.getByLabel("Claim link")).toBeVisible();
  expect(await overflow()).toBeLessThanOrEqual(0);
});

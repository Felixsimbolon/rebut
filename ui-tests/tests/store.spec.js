const { test, expect } = require("@playwright/test");
const { newUser, signUp, openEvent, url } = require("./helpers");

// Buys one ticket and returns once the order is held and the payment step is up.
async function buyOne(page) {
  await openEvent(page);
  await page.getByRole("button", { name: /^Buy 1 ticket$/ }).click();
  await expect(page.getByRole("heading", { name: "Checkout" })).toBeVisible();
  await expect(page.locator("#o-status")).toHaveText("HELD");
}

test("buy a ticket, pay with the approved card, order is CONFIRMED in My orders", async ({ page }) => {
  await signUp(page, newUser());
  await buyOne(page);

  await page.getByRole("button", { name: /with this test card$/ }).click();
  await expect(page.locator("#o-status")).toHaveText("CONFIRMED", { timeout: 30_000 });

  await page.getByRole("link", { name: "My orders" }).click();
  await expect(page.getByRole("heading", { name: "My orders" })).toBeVisible();
  await expect(page.locator("#order-list .eticket").first()).toContainText("CONFIRMED");
});

test("a visitor without an account is asked to log in before buying", async ({ page }) => {
  await openEvent(page);
  await expect(page.locator("#choose-gate")).toBeVisible();
  await expect(page.locator("#choose-gate").getByRole("link", { name: "Log in" })).toBeVisible();
});

test("pay an order by its payment code in Rebut Pay", async ({ page }) => {
  await signUp(page, newUser());
  await buyOne(page);

  const code = (await page.locator("#code-value").innerText()).replace(/\s/g, "");
  expect(code).toMatch(/^\d{16}$/);

  // Rebut Pay needs no login. In fixture mode it shares the tab's simulated orders, so it opens in this tab.
  await page.goto(url("/pay.html"));
  await page.getByLabel("Payment code").fill(code);
  await page.getByRole("button", { name: "Find payment" }).click();
  await expect(page.locator("#pay-chip")).toHaveText("WAITING FOR PAYMENT");

  await page.getByRole("button", { name: /^Pay Rp/ }).click();
  await expect(page.locator("#pay-chip")).toHaveText("CONFIRMED", { timeout: 30_000 });
  await expect(page.locator("#pay-note")).toContainText("has been paid");

  await page.goto(url("/#orders"));
  await expect(page.locator("#order-list .eticket").first()).toContainText("CONFIRMED");
});

const { test, expect } = require("@playwright/test");
const { stack, newUser, signUp, url } = require("./helpers");

// The seeded fixture event with numbered stalls. A stack run has no such event unless it is created first.
const SEATED_EVENT = "Paper Lantern Theatre";

test.skip(stack, "needs the seeded fixture event with numbered seats");

async function openStalls(page) {
  await page.goto(url("/"));
  await page.getByRole("link", { name: SEATED_EVENT }).click();
  await expect(page.locator("#seat-map button.seat").first()).toBeVisible();
}

test("pick two seats on the map and buy them; the order shows their labels", async ({ page }) => {
  await signUp(page, newUser());
  await openStalls(page);
  await expect(page.getByRole("button", { name: "Seat A5, taken" })).toHaveAttribute("aria-disabled", "true");
  await expect(page.getByRole("button", { name: "Pick seats" })).toBeDisabled();

  await page.getByRole("button", { name: "Seat B3, free" }).click();
  await page.getByRole("button", { name: "Seat B4, free" }).click();
  await expect(page.locator("#seat-chosen")).toContainText("B3, B4");
  await page.getByRole("button", { name: "Buy 2 tickets" }).click();

  await expect(page.locator("#o-status")).toHaveText("HELD");
  await expect(page.locator("#o-details")).toContainText("seats B3, B4");
  await page.getByRole("link", { name: "My orders" }).click();
  await expect(page.locator("#order-list .eticket").first()).toContainText("B3, B4");

  await openStalls(page);
  await expect(page.getByRole("button", { name: "Seat B3, taken" })).toHaveAttribute("aria-disabled", "true");
});

test("the arrow keys move around the seat map and Space picks a seat", async ({ page }) => {
  await openStalls(page);
  await page.getByRole("button", { name: "Seat A1, free" }).focus();
  await page.keyboard.press("ArrowRight");
  await page.keyboard.press("ArrowDown");
  await expect(page.getByRole("button", { name: "Seat B2, free" })).toBeFocused();
  await page.keyboard.press("Space");
  await expect(page.getByRole("button", { name: "Seat B2, free" })).toHaveAttribute("aria-pressed", "true");
});

test("best available seats are picked side by side", async ({ page }) => {
  await signUp(page, newUser());
  await openStalls(page);
  await page.getByRole("radio", { name: "Best available seats" }).check();
  await page.getByRole("button", { name: "One ticket more" }).click();
  await page.getByRole("button", { name: "Buy 2 tickets" }).click();

  await expect(page.locator("#o-status")).toHaveText("HELD");
  // The middle of row A is sold in the sample data, so the best pair left in it starts at seat 3.
  await expect(page.locator("#o-details")).toContainText("seats A3, A4");
});

test("the seat map scrolls inside its box on a narrow screen, not the page", async ({ page }) => {
  await page.setViewportSize({ width: 375, height: 800 });
  await openStalls(page);
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  expect(overflow).toBeLessThanOrEqual(0);
  const box = await page.locator("#seat-map button.seat").first().boundingBox();
  expect(box.width).toBeGreaterThanOrEqual(44);
  expect(box.height).toBeGreaterThanOrEqual(44);
});

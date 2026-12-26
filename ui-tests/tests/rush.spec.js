const { test, expect } = require("@playwright/test");
const { stack, url } = require("./helpers");

test("a rush runs and Buy it yourself reaches CONFIRMED", async ({ page }) => {
  // ?idle keeps the simulation from starting a rush by itself, so the test starts it through the form.
  await page.goto(url(stack ? "/rush.html" : "/rush.html?idle"));
  // Stop rush is off until the first snapshot says whether a rush is running, so wait for that snapshot first.
  await expect(page.locator("#run-line")).not.toHaveText("Reading the rush state.");
  // A real stack may still be running an earlier rush, and Start rush is off until it ends.
  if (stack && (await page.getByRole("button", { name: "Stop rush" }).isEnabled())) await page.getByRole("button", { name: "Stop rush" }).click();

  // A small rush: 10 buyers take at most 40 of the 200 tickets, and the smallest stand has 30, so the manual buy here
  // and, in stack mode, the store tests that run after this one still find tickets. With 20 buyers and 40 tickets the
  // store test ran into SOLD_OUT in CI.
  await page.getByRole("spinbutton", { name: /^Buyers/ }).fill("10");
  await page.getByRole("spinbutton", { name: /^Tickets/ }).fill("200");
  await page.getByRole("spinbutton", { name: /^Bots/ }).fill("0");
  await page.getByRole("checkbox", { name: "Waiting room" }).uncheck();
  await page.getByRole("button", { name: "Start rush" }).click();
  await expect(page.locator("#run-line")).not.toHaveText("No rush yet.");
  await expect.poll(async () => Number(await page.locator("#h-sold").innerText()), { timeout: 30_000 }).toBeGreaterThan(0);

  await expect(page.locator("#buy-choose")).toBeVisible();
  await page.getByRole("button", { name: /^Buy 1 ticket/ }).click();
  await expect(page.locator("#o-status")).toHaveText("HELD", { timeout: 30_000 });

  await page.locator("#pay-go").click();
  await expect(page.locator("#o-status")).toHaveText("CONFIRMED", { timeout: 30_000 });
});

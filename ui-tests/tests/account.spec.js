const { test, expect } = require("@playwright/test");
const { newUser, signUp, logIn, url } = require("./helpers");

test("sign up, log out, log in again", async ({ page }) => {
  const user = newUser();
  await signUp(page, user);
  await expect(page.locator("#rb-account")).toContainText(user.username);

  await page.getByRole("button", { name: "Log out" }).click();
  await expect(page.getByRole("link", { name: "Log in" })).toBeVisible();
  await expect(page.getByRole("button", { name: "Log out" })).toHaveCount(0);

  await logIn(page, user);
  await expect(page.locator("#rb-account")).toContainText(user.username);
});

test("a wrong password is refused with a message", async ({ page }) => {
  const user = newUser();
  await signUp(page, user);
  await page.getByRole("button", { name: "Log out" }).click();
  // Logging out is a request; opening the next page before it is answered can still find the session.
  await expect(page.getByRole("link", { name: "Log in" })).toBeVisible();

  await page.goto(url("/login.html"));
  await page.getByLabel("Username").fill(user.username);
  await page.getByLabel("Password", { exact: true }).fill("not-the-password");
  await page.getByRole("button", { name: "Log in", exact: true }).click();
  await expect(page.locator("#auth-message")).toHaveClass(/error/);
  await expect(page.getByRole("button", { name: "Log out" })).toHaveCount(0);
});

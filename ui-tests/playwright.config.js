const { defineConfig } = require("@playwright/test");

// UI_MODE=stack runs the same flows against the real demo service (BASE_URL, default :8085) without ?fixture.
const stack = process.env.UI_MODE === "stack";
const baseURL = process.env.BASE_URL || (stack ? "http://localhost:8085" : "http://127.0.0.1:4173");

module.exports = defineConfig({
  testDir: "./tests",
  timeout: stack ? 90_000 : 45_000,
  expect: { timeout: 10_000 },
  // Each test owns its browser storage, so tests could run in parallel; one worker keeps the stack mode from racing on shared inventory.
  workers: stack ? 1 : 2,
  retries: 0,
  reporter: [["list"], ["html", { open: "never", outputFolder: "playwright-report" }]],
  outputDir: "test-results",
  use: {
    baseURL,
    // The Windows dev box has Chrome but not always the bundled Chromium download.
    channel: process.env.PW_CHANNEL || "chrome",
    trace: "retain-on-failure",
  },
  webServer: stack ? undefined : {
    command: "node static-server.js",
    url: "http://127.0.0.1:4173/",
    reuseExistingServer: false,
  },
});

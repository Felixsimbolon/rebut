// The fixture store has no streams, so the other specs only see the page poll. Here it gets fake ones, which
// answer from the same simulation, to run the page's EventSource code and its fallback.
const { test, expect } = require("@playwright/test");
const { stack, newUser, signUp, url } = require("./helpers");

test.skip(stack, "fake streams are added to the fixture store");

// The two places in common.js where the fixture store is wired in.
const IMPORT = 'const fixture = await import("./fixture-store.js");';
const WIRING = "store: fixture.storeApi()";

// Runs in the page, inside common.js. window.__asked records which reads the page made and what the streams did.
const FAKE_STREAMS = `
const simulated = fixture.storeApi();
window.__asked = { polls: 0, log: [] };
const fake = (kind, read, message) => {
  window.__asked.log.push(kind + " opened");
  const listeners = {};
  let sent, closed = false;
  const stream = {
    onerror: null,
    addEventListener: (name, listener) => { listeners[name] = listener; },
    close: () => {
      if (!closed) window.__asked.log.push(kind + " closed");
      closed = true;
      clearInterval(timer);
    },
  };
  const timer = setInterval(async () => {
    if (window.__refuseStreams) {
      clearInterval(timer);
      stream.onerror();
      return;
    }
    const { body } = await read();
    const data = JSON.stringify(message(body));
    if (!closed && data !== sent) {
      sent = data;
      listeners[kind]({ data });
    }
  }, 300);
  return stream;
};
const streamed = {
  ...simulated,
  me: (eventId) => { window.__asked.polls++; return simulated.me(eventId); },
  queueStream: (eventId) => fake("queue", () => simulated.me(eventId), (body) => body),
  orderStream: (orderId) => fake("status", () => simulated.get(orderId), (body) => ({ orderId, status: body.status })),
};
`;

async function addFakeStreams(page) {
  await page.route("**/common.js", async (route) => {
    const response = await route.fetch();
    const body = await response.text();
    if (!body.includes(IMPORT) || !body.includes(WIRING)) {
      throw new Error("common.js no longer wires the fixture store the way this spec expects");
    }
    await route.fulfill({
      response,
      body: body.replace(IMPORT, IMPORT + FAKE_STREAMS).replace(WIRING, "store: streamed"),
    });
  });
}

// Through the waiting room of the seeded event that has one, then pays.
async function buyThroughTheQueue(page) {
  await signUp(page, newUser());
  await page.goto(url("/"));
  await page.getByRole("link", { name: "Sunrise Valley Festival" }).click();
  await page.getByRole("button", { name: /^Buy 1 ticket$/ }).click();
  await expect(page.locator("#o-status")).toHaveText("HELD", { timeout: 30_000 });
  await page.getByRole("button", { name: /with this test card$/ }).click();
  await expect(page.locator("#o-status")).toHaveText("CONFIRMED", { timeout: 40_000 });
}

const asked = (page) => page.evaluate(() => window.__asked);

test.describe("event streams", () => {
  test.setTimeout(90_000);

  test("with streams the page follows the queue and the order without polling the queue", async ({ page }) => {
    await addFakeStreams(page);
    await buyThroughTheQueue(page);

    const { polls, log } = await asked(page);
    expect(polls).toBe(0);
    expect(log).toEqual(expect.arrayContaining(["queue opened", "queue closed", "status opened", "status closed"]));
  });

  test("with refused streams the page polls", async ({ page }) => {
    await page.addInitScript(() => { window.__refuseStreams = true; });
    await addFakeStreams(page);
    await buyThroughTheQueue(page);

    const { polls } = await asked(page);
    expect(polls).toBeGreaterThan(2);
  });
});

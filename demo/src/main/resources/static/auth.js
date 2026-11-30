// The log in and sign up pages: one script, the mode comes from <body data-mode>.
import { logIn, session, signUp, withSearch } from "./account.js";
import { $, problem, showSimulatedNotice, simulated } from "./common.js";

const mode = document.body.dataset.mode;
// The same rules as the demo service, so a typo is caught before the round trip; the service checks again.
const USERNAME = /^[a-z0-9_.-]{3,32}$/;
const EMAIL = /^[^@\s]+@[^@\s]+\.[^@\s]+$/;

/** Where to go after: a path on this site from ?next=, else the store. Anything that leaves the site is ignored. */
function destination() {
  const next = new URLSearchParams(location.search).get("next");
  if (next) {
    try {
      const target = new URL(next, location.href);
      if (target.origin === location.origin) return target.pathname + target.search + target.hash;
    } catch (e) {
      // A next that is not a URL is dropped.
    }
  }
  return withSearch("./");
}

function say(text, isError) {
  const node = $("auth-message");
  node.textContent = text;
  node.className = isError ? "message error" : "message";
}

function mistake(username, password, email) {
  if (!USERNAME.test(username)) return ["username", "The username needs 3 to 32 characters: letters, digits, dot, dash or underscore."];
  if (mode === "signup" && password.length < 8) return ["password", "The password needs at least 8 characters."];
  if (mode === "login" && password === "") return ["password", "Type your password."];
  if (mode === "signup" && email && !EMAIL.test(email)) return ["email", "That does not look like an email address. Use name@example.com or leave it empty."];
  return null;
}

$("show-password").addEventListener("change", (event) => {
  $("password").type = event.target.checked ? "text" : "password";
});

$("auth-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  const username = $("username").value.trim().toLowerCase();
  const password = $("password").value;
  const email = mode === "signup" ? $("email").value.trim() : "";
  const wrong = mistake(username, password, email);
  if (wrong) {
    say(wrong[1], true);
    $(wrong[0]).focus();
    return;
  }
  // The button goes off before the call, so a double click cannot send two sign ups.
  $("auth-go").disabled = true;
  say(mode === "signup" ? "Creating the account." : "Logging in.", false);
  const res = mode === "signup" ? await signUp(username, password, email) : await logIn(username, password);
  if (res.status === 200 || res.status === 201) {
    say("Done. Taking you back.", false);
    location.assign(destination());
    return;
  }
  $("auth-go").disabled = false;
  say(problem(res), true);
  $(res.status === 409 || res.status === 400 ? "username" : "password").focus();
});

async function start() {
  showSimulatedNotice();
  if (simulated && mode === "login") $("fixture-hint").hidden = false;
  const me = await session();
  if (me.authenticated) {
    $("auth-form").hidden = true;
    $("auth-done-text").textContent = "You are logged in as " + me.username + ".";
    $("auth-store").href = destination();
    $("auth-done").hidden = false;
  }
}

start();

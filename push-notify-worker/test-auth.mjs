import assert from "node:assert/strict";
import { test } from "node:test";
import worker from "./cat-ai-worker.js";

const env = {
  CAT_ACCESS_PASSWORD: "test-only-random-password-123",
  CAT_SESSION_SECRET: "test-only-session-signing-key-with-adequate-length",
  AI: { run: async () => ({ response: "Worker AI reply" }) }
};

async function post(body, bindings = env) {
  return worker.fetch(new Request("https://cat.example.workers.dev", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify(body)
  }), bindings);
}

test("login rejects wrong password and issues a signed session for valid password", async () => {
  const denied = await post({ type: "login", password: "wrong-password" });
  assert.equal(denied.status, 401);

  const accepted = await post({ type: "login", password: env.CAT_ACCESS_PASSWORD });
  assert.equal(accepted.status, 200);
  const session = await accepted.json();
  assert.equal(typeof session.sessionToken, "string");
  assert.equal(session.expiresIn, 12 * 60 * 60);
});

test("chat accepts a worker session and rejects missing or forged sessions", async () => {
  const login = await post({ type: "login", password: env.CAT_ACCESS_PASSWORD });
  const { sessionToken } = await login.json();

  const accepted = await post({ type: "cat", sessionToken, said: "hello" });
  assert.equal(accepted.status, 200);
  assert.equal((await accepted.json()).reply, "Worker AI reply");

  const missing = await post({ type: "cat", said: "hello" });
  assert.equal(missing.status, 401);
  const forged = await post({ type: "cat", sessionToken: `${sessionToken}x`, said: "hello" });
  assert.equal(forged.status, 401);
});

test("login fails closed when Worker secrets are missing or weak", async () => {
  const response = await post(
    { type: "login", password: env.CAT_ACCESS_PASSWORD },
    { ...env, CAT_ACCESS_PASSWORD: "short", CAT_SESSION_SECRET: "" }
  );
  assert.equal(response.status, 503);
});

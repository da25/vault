import assert from "node:assert/strict";
import test from "node:test";
import { copyStreamUrl, launchInPlayer } from "../src/features/vault/lib/playback.ts";

const path = "/api/playback/streams/test-ticket";
const origin = "http://localhost:3000";

function browser(t, location, writeText, prompt) {
  for (const [key, value] of Object.entries({
    window: { location: { origin, ...location }, prompt },
    navigator: { clipboard: { writeText } },
  })) {
    const previous = Object.getOwnPropertyDescriptor(globalThis, key);
    Object.defineProperty(globalThis, key, { value, configurable: true });
    t.after(() => {
      if (previous) Object.defineProperty(globalThis, key, previous);
      else delete globalThis[key];
    });
  }
}

test("external players receive the same-origin ticket and launch errors reach the caller", (t) => {
  const assign = t.mock.fn();
  browser(t, { assign });
  launchInPlayer("iina", path);
  const uri = new URL(assign.mock.calls[0].arguments[0]);
  assert.equal(uri.protocol, "iina:");
  assert.equal(uri.searchParams.get("url"), origin + path);
  assign.mock.mockImplementation(() => {
    throw new Error("Launch blocked");
  });
  assert.throws(() => launchInPlayer("vlc", path), /Launch blocked/);
});

test("clipboard denial offers manual copy without claiming success", async (t) => {
  const write = t.mock.fn(async () => {});
  const prompt = t.mock.fn();
  browser(t, {}, write, prompt);
  assert.equal(await copyStreamUrl(path), "copied");
  assert.equal(write.mock.calls[0].arguments[0], origin + path);
  assert.equal(prompt.mock.callCount(), 0);
  write.mock.mockImplementation(async () => {
    throw new Error("Permission denied");
  });
  assert.equal(await copyStreamUrl(path), "manual");
  assert.equal(prompt.mock.calls[0].arguments[1], origin + path);
});

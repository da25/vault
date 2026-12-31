import assert from "node:assert/strict";
import test from "node:test";
import {
  canLink,
  linkedAccounts,
  supportsPlayback,
} from "../src/features/vault/lib/linkedAccounts.ts";

const watch = { id: "simkl", accountCardinality: "SINGLE", capabilities: ["WATCHLIST"] };
const inventory = {
  id: "real_debrid",
  accountCardinality: "MULTIPLE",
  capabilities: ["INVENTORY", "PLAYBACK"],
};
const link = (provider, id) => ({
  id,
  provider: provider.id,
  externalAccountId: id,
  status: "ACTIVE",
});

test("disabling service discovery preserves the link without exposing unsupported actions", () => {
  const saved = link(watch, "one");
  const accounts = linkedAccounts([saved], []);
  assert.equal(accounts.allAccounts[0].id, saved.id);
  assert.equal(accounts.watchlistAccount, undefined);
  assert.deepEqual(accounts.inventoryAccounts, []);
  assert.equal(supportsPlayback(accounts.allAccounts[0]), false);
  assert.equal(supportsPlayback(undefined), false);
  assert.equal(linkedAccounts([saved], [watch]).watchlistAccount.id, saved.id);
});

test("links survive expired grants and cardinality limits additions independently of reconnect", () => {
  const expired = { ...link(watch, "one"), status: "REAUTHORIZATION_REQUIRED" };
  const accounts = linkedAccounts(
    [expired, link(inventory, "two"), link(inventory, "three")],
    [watch, inventory],
  );
  assert.equal(accounts.watchlistAccount.status, expired.status);
  assert.equal(canLink(watch, accounts.allAccounts), false);
  assert.equal(canLink(watch, []), true);
  assert.equal(canLink(inventory, accounts.allAccounts), true);
  assert.deepEqual(
    accounts.inventoryAccounts.map((a) => a.id),
    ["two", "three"],
  );
  assert.ok(accounts.inventoryAccounts.every(supportsPlayback));
});

test("inventory alone never implies playback or watchlist even with a familiar service ID", () => {
  const accounts = linkedAccounts(
    [link(watch, "one")],
    [{ ...watch, capabilities: ["INVENTORY"] }],
  );
  assert.equal(accounts.watchlistAccount, undefined);
  assert.equal(accounts.inventoryAccounts.length, 1);
  assert.equal(supportsPlayback(accounts.inventoryAccounts[0]), false);
});

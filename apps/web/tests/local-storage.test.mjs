import assert from "node:assert/strict";
import test from "node:test";
import {
  clearStorageCache,
  readRawStorage,
  writeRawStorage,
} from "../src/features/vault/lib/useLocalStorage.ts";

test("readRawStorage and writeRawStorage cache reads and persist to localStorage", () => {
  const backing = new Map();
  let getItemCalls = 0;

  const originalWindow = globalThis.window;
  globalThis.window = {
    localStorage: {
      getItem(key) {
        getItemCalls += 1;
        return backing.has(key) ? backing.get(key) : null;
      },
      setItem(key, value) {
        backing.set(key, String(value));
      },
    },
    addEventListener() {},
  };

  try {
    clearStorageCache();
    assert.equal(readRawStorage("vault.player"), null);
    assert.equal(readRawStorage("vault.player"), null);
    assert.equal(getItemCalls, 1);

    writeRawStorage("vault.player", "iina");
    assert.equal(backing.get("vault.player"), "iina");
    assert.equal(readRawStorage("vault.player"), "iina");
    assert.equal(getItemCalls, 1);

    clearStorageCache();
    assert.equal(readRawStorage("vault.player"), "iina");
    assert.equal(getItemCalls, 2);
  } finally {
    clearStorageCache();
    globalThis.window = originalWindow;
  }
});

test("writeRawStorage tolerates localStorage quota or private-mode errors", () => {
  const originalWindow = globalThis.window;
  globalThis.window = {
    localStorage: {
      getItem() {
        throw new Error("SecurityError");
      },
      setItem() {
        throw new Error("QuotaExceededError");
      },
    },
    addEventListener() {},
  };

  try {
    clearStorageCache();
    assert.equal(readRawStorage("vault.sound"), null);
    writeRawStorage("vault.sound", "false");
    assert.equal(readRawStorage("vault.sound"), "false");
  } finally {
    clearStorageCache();
    globalThis.window = originalWindow;
  }
});

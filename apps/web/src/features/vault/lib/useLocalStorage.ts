"use client";

import { useSyncExternalStore } from "react";

interface StorageOptions<T> {
  serializer: (value: T) => string;
  deserializer: (raw: string) => T;
}

const listenersByKey = new Map<string, Set<() => void>>();
const rawCache = new Map<string, string | null>();
let storageListenerAttached = false;

function notifyKey(key: string): void {
  const listeners = listenersByKey.get(key);
  if (!listeners) return;
  for (const listener of listeners) {
    listener();
  }
}

function handleStorageEvent(event: StorageEvent): void {
  if (event.storageArea && event.storageArea !== window.localStorage) return;
  if (event.key === null) {
    rawCache.clear();
    for (const key of listenersByKey.keys()) {
      notifyKey(key);
    }
    return;
  }
  rawCache.set(event.key, event.newValue);
  notifyKey(event.key);
}

function ensureStorageListener(): void {
  if (storageListenerAttached || typeof window === "undefined") return;
  window.addEventListener("storage", handleStorageEvent);
  storageListenerAttached = true;
}

export function readRawStorage(key: string): string | null {
  if (rawCache.has(key)) {
    return rawCache.get(key) ?? null;
  }
  if (typeof window === "undefined") return null;
  try {
    const raw = window.localStorage.getItem(key);
    rawCache.set(key, raw);
    return raw;
  } catch {
    return null;
  }
}

export function writeRawStorage(key: string, raw: string): void {
  rawCache.set(key, raw);
  if (typeof window !== "undefined") {
    try {
      window.localStorage.setItem(key, raw);
    } catch {
      // Ignore quota / private-mode storage errors while keeping in-memory state consistent.
    }
  }
  notifyKey(key);
}

export function clearStorageCache(): void {
  rawCache.clear();
}

function subscribe(key: string, onStoreChange: () => void): () => void {
  ensureStorageListener();
  let listeners = listenersByKey.get(key);
  if (!listeners) {
    listeners = new Set();
    listenersByKey.set(key, listeners);
  }
  listeners.add(onStoreChange);
  return () => {
    listeners.delete(onStoreChange);
    if (listeners.size === 0) {
      listenersByKey.delete(key);
    }
  };
}

/**
 * SSR-safe persisted localStorage hook backed by React 19 `useSyncExternalStore`.
 * Caches raw reads in memory and stays synchronized across same-tab components and browser tabs.
 */
export function useLocalStorage<T>(
  key: string,
  defaultValue: T,
  options: StorageOptions<T>,
): readonly [T, (next: T | ((prev: T) => T)) => void] {
  const raw = useSyncExternalStore(
    (onStoreChange) => subscribe(key, onStoreChange),
    () => readRawStorage(key),
    () => null,
  );

  const value = raw === null ? defaultValue : options.deserializer(raw);

  const setValue = (next: T | ((prev: T) => T)) => {
    const currentRaw = readRawStorage(key);
    const current = currentRaw === null ? defaultValue : options.deserializer(currentRaw);
    const resolved = typeof next === "function" ? (next as (prev: T) => T)(current) : next;
    writeRawStorage(key, options.serializer(resolved));
  };

  return [value, setValue] as const;
}

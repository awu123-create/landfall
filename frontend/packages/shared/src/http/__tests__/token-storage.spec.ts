import { describe, expect, it, vi } from "vitest";
import { createTokenStorage, type StorageLike } from "../token-storage";

function createMemoryStorage(): StorageLike {
  const map = new Map<string, string>();
  return {
    getItem: (key) => map.get(key) ?? null,
    setItem: (key, value) => {
      map.set(key, value);
    },
    removeItem: (key) => {
      map.delete(key);
    },
  };
}

describe("createTokenStorage", () => {
  it("trims whitespace tokens and isolates user/admin keys", () => {
    const backing = createMemoryStorage();
    const userStorage = createTokenStorage("landfall:user:token", backing);
    const adminStorage = createTokenStorage("landfall:admin:token", backing);

    userStorage.set("  user-token-1  ");
    adminStorage.set("admin-token-2");

    expect(userStorage.get()).toBe("user-token-1");
    expect(adminStorage.get()).toBe("admin-token-2");

    userStorage.set("   ");
    expect(userStorage.get()).toBeNull();
    expect(adminStorage.get()).toBe("admin-token-2");

    adminStorage.clear();
    expect(adminStorage.get()).toBeNull();
  });

  it("falls back to in-memory session and warns once when browser storage throws", () => {
    const warnSpy = vi.spyOn(console, "warn").mockImplementation(() => {});
    const brokenStorage: StorageLike = {
      getItem: () => {
        throw new Error("SecurityError");
      },
      setItem: () => {
        throw new Error("QuotaExceededError");
      },
      removeItem: () => {
        throw new Error("SecurityError");
      },
    };

    const storage = createTokenStorage("landfall:user:token", brokenStorage);
    expect(storage.get()).toBeNull();

    storage.set("in-memory-token");
    expect(storage.get()).toBe("in-memory-token");

    storage.clear();
    expect(storage.get()).toBeNull();
    expect(warnSpy).toHaveBeenCalledTimes(1);

    warnSpy.mockRestore();
  });
});

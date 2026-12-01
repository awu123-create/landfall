export interface StorageLike {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
  removeItem(key: string): void;
}

export interface TokenStorage {
  get(): string | null;
  set(token: string): void;
  clear(): void;
}

function normalizeToken(raw: string | null | undefined): string | null {
  if (typeof raw !== "string") {
    return null;
  }
  const trimmed = raw.trim();
  return trimmed.length > 0 ? trimmed : null;
}

function resolveDefaultStorage(): StorageLike | null {
  if (typeof globalThis === "undefined" || !("localStorage" in globalThis)) {
    return null;
  }
  try {
    return globalThis.localStorage;
  } catch (error) {
    console.warn("浏览器 localStorage 不可用，会话令牌将仅保存在内存中。", error);
    return null;
  }
}

/**
 * 隔离读写单端会话令牌：统一裁剪空白字符，并在浏览器禁用存储时降级到内存态避免中断鉴权回调。
 */
export function createTokenStorage(
  storageKey: string,
  storage: StorageLike | null = resolveDefaultStorage(),
): TokenStorage {
  let memoryToken: string | null = null;
  let hasWarnedStorageFailure = false;

  const warnOnce = (action: string, error: unknown): void => {
    if (!hasWarnedStorageFailure) {
      hasWarnedStorageFailure = true;
      console.warn(`会话存储 ${action}(${storageKey}) 失败，已降级为内存会话。`, error);
    }
  };

  if (storage) {
    try {
      memoryToken = normalizeToken(storage.getItem(storageKey));
    } catch (error) {
      warnOnce("getItem", error);
    }
  }

  return {
    get(): string | null {
      if (storage) {
        try {
          memoryToken = normalizeToken(storage.getItem(storageKey));
        } catch (error) {
          warnOnce("getItem", error);
        }
      }
      return memoryToken;
    },

    set(token: string): void {
      const normalized = normalizeToken(token);
      memoryToken = normalized;
      if (!storage) {
        return;
      }
      try {
        if (normalized) {
          storage.setItem(storageKey, normalized);
        } else {
          storage.removeItem(storageKey);
        }
      } catch (error) {
        warnOnce("setItem", error);
      }
    },

    clear(): void {
      memoryToken = null;
      if (!storage) {
        return;
      }
      try {
        storage.removeItem(storageKey);
      } catch (error) {
        warnOnce("removeItem", error);
      }
    },
  };
}

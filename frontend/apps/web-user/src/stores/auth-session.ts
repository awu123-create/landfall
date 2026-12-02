import { createTokenStorage } from "@landfall/shared";
import { defineStore } from "pinia";
import { ref } from "vue";

export type AuthDialogMode = "login" | "register";
export const USER_TOKEN_STORAGE_KEY = "landfall:user:token";

const tokenStorage = createTokenStorage(USER_TOKEN_STORAGE_KEY);

export const useAuthSessionStore = defineStore("auth-session", () => {
  const token = ref<string | null>(tokenStorage.get());
  const isAuthDialogOpen = ref(false);
  const authDialogMode = ref<AuthDialogMode>("login");
  const authNotice = ref<string | null>(null);

  function setToken(nextToken: string): void {
    tokenStorage.set(nextToken);
    token.value = nextToken;
  }

  function clearSession(): void {
    tokenStorage.clear();
    token.value = null;
  }

  function openAuthDialog(mode: AuthDialogMode = "login", notice?: string): void {
    authDialogMode.value = mode;
    authNotice.value = notice ?? null;
    isAuthDialogOpen.value = true;
  }

  function setAuthDialogMode(mode: AuthDialogMode): void {
    authDialogMode.value = mode;
    authNotice.value = null;
  }

  function closeAuthDialog(): void {
    isAuthDialogOpen.value = false;
    authNotice.value = null;
  }

  return {
    token,
    isAuthDialogOpen,
    authDialogMode,
    authNotice,
    setToken,
    clearSession,
    openAuthDialog,
    setAuthDialogMode,
    closeAuthDialog,
  };
});

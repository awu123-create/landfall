import { ref } from "vue";
import { createTokenStorage } from "@landfall/shared";
import { defineStore } from "pinia";

const tokenStorage = createTokenStorage("landfall:user:token");

export const useAuthSessionStore = defineStore("auth-session", () => {
  const token = ref<string | null>(tokenStorage.get());

  function clearSession(): void {
    tokenStorage.clear();
    token.value = null;
  }

  return {
    token,
    clearSession,
  };
});

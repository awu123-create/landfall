import { configureApiClient } from "@landfall/shared";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import { createApp } from "vue";
import App from "./App.vue";
import { handleAccountForbiddenError, handleUnauthorizedAuthError } from "./features/auth";
import { router } from "./router";
import { useAuthSessionStore } from "./stores/auth-session";
import "./styles/main.css";

const app = createApp(App);
const pinia = createPinia();
const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      retry: false,
      refetchOnWindowFocus: false,
      staleTime: 5 * 60 * 1000,
    },
  },
});

app.use(pinia);

const authSession = useAuthSessionStore(pinia);
configureApiClient({
  getToken: () => authSession.token,
  onUnauthorized: (error) => {
    handleUnauthorizedAuthError(error, authSession, queryClient);
  },
  onForbidden: (error) => {
    handleAccountForbiddenError(error, authSession, queryClient);
  },
});

app.use(VueQueryPlugin, { queryClient });
app.use(router);
app.mount("#app");

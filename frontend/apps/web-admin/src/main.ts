import { configureApiClient } from "@landfall/shared";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import { createApp } from "vue";
import App from "./App.vue";
import { handleAdminForbiddenError, handleAdminUnauthorized } from "./features/admin-auth";
import { router } from "./router";
import { useAdminSessionStore } from "./stores/admin-session";
import "./styles/main.css";

const app = createApp(App);
const pinia = createPinia();
const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      retry: false,
      refetchOnWindowFocus: false,
    },
  },
});

app.use(pinia);

const adminSession = useAdminSessionStore(pinia);
configureApiClient({
  getToken: () => adminSession.token,
  onUnauthorized: () => {
    handleAdminUnauthorized({
      clearSession: adminSession.clearSession,
      queryClient,
      router,
    });
  },
  onForbidden: (error) => {
    handleAdminForbiddenError(error, adminSession.token, {
      clearSession: adminSession.clearSession,
      queryClient,
      router,
    });
  },
});

app.use(VueQueryPlugin, { queryClient });
app.use(router);
app.mount("#app");

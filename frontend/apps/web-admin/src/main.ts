import { configureApiClient } from "@landfall/shared";
import { VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import { createApp } from "vue";
import App from "./App.vue";
import { router } from "./router";
import { useAdminSessionStore } from "./stores/admin-session";
import "./styles/main.css";

const app = createApp(App);
const pinia = createPinia();

app.use(pinia);

const adminSession = useAdminSessionStore(pinia);
configureApiClient({
  getToken: () => adminSession.token,
  onUnauthorized: () => {
    adminSession.clearSession();
  },
});

app.use(VueQueryPlugin, {
  queryClientConfig: {
    defaultOptions: {
      queries: {
        retry: false,
        refetchOnWindowFocus: false,
      },
    },
  },
});
app.use(router);
app.mount("#app");

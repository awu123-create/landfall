import { configureApiClient } from "@landfall/shared";
import { VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import { createApp } from "vue";
import App from "./App.vue";
import { router } from "./router";
import { useAuthSessionStore } from "./stores/auth-session";
import "./styles/main.css";

const app = createApp(App);
const pinia = createPinia();

app.use(pinia);

const authSession = useAuthSessionStore(pinia);
configureApiClient({
  getToken: () => authSession.token,
  onUnauthorized: () => {
    authSession.clearSession();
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

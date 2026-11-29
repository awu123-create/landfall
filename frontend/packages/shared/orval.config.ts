import { defineConfig } from "orval";
import { transformLandfallOpenApi } from "./orval-transformer";

export default defineConfig({
  landfall: {
    input: {
      target: "./openapi.json",
      override: {
        transformer: transformLandfallOpenApi,
      },
    },
    output: {
      mode: "tags-split",
      target: "./src/api/generated/endpoints.ts",
      schemas: "./src/api/generated/model",
      client: "axios-functions",
      clean: true,
      override: {
        mutator: {
          path: "./src/http/mutator.ts",
          name: "customInstance",
        },
      },
    },
  },
});

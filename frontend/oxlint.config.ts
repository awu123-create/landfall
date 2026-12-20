import { defineConfig } from "oxlint";

interface RestrictedImportPattern {
  group: string[];
  message: string;
}

const NO_RAW_AXIOS_PATH = {
  name: "axios",
  message: "双前端禁止手写裸 axios 请求，请使用 @landfall/shared 导出的生成客户端。",
};

const NO_DEEP_FEATURE_IMPORT_PATTERNS: RestrictedImportPattern[] = [
  {
    group: ["@/features/*/*", "!@/features/*/index", "!@/features/*/index.ts"],
    message:
      "禁止跨特性深层导入私有文件，请经由 @/features/<domain>（或其 index.ts）导入公开出口。",
  },
  {
    group: ["**/features/*/*", "!**/features/*/index", "!**/features/*/index.ts"],
    message: "禁止通过相对路径深层导入特性私有文件，请经由 @/features/<domain> 导入公开出口。",
  },
];

function restrictAppImports(extraPatterns: RestrictedImportPattern[] = []) {
  return {
    "no-restricted-imports": [
      "error",
      {
        paths: [NO_RAW_AXIOS_PATH],
        patterns: [...NO_DEEP_FEATURE_IMPORT_PATTERNS, ...extraPatterns],
      },
    ],
  } as const;
}

export default defineConfig({
  ignorePatterns: [
    "**/dist/**",
    "**/node_modules/**",
    "packages/shared/src/api/generated/**",
    "packages/shared/src/mocks/generated/**",
  ],
  plugins: ["typescript", "vue", "oxc", "import"],
  categories: {
    correctness: "error",
  },
  rules: {
    "typescript/no-explicit-any": "error",
    "typescript/no-non-null-assertion": "error",
    "oxc/no-const-enum": "error",
    "no-console": ["warn", { allow: ["warn", "error"] }],
    "no-restricted-imports": [
      "error",
      {
        patterns: NO_DEEP_FEATURE_IMPORT_PATTERNS,
      },
    ],
  },
  overrides: [
    {
      files: ["apps/*/src/**/*.{ts,vue}"],
      rules: restrictAppImports(),
    },
    {
      files: ["apps/*/src/views/**/*.{ts,vue}"],
      rules: restrictAppImports([
        {
          group: ["@/views/**", "**/views/**", "./*View.vue"],
          message: "views/ 薄页面壳之间禁止互相导入，复用请下沉至 features/ 或 layouts/。",
        },
      ]),
    },
    {
      files: ["apps/*/src/layouts/**/*.{ts,vue}"],
      rules: restrictAppImports([
        {
          group: ["@/views/**", "**/views/**"],
          message: "layouts/ 全局布局壳禁止反向导入 views/ 页面组件。",
        },
      ]),
    },
    {
      files: ["apps/*/src/features/**/*.{ts,vue}"],
      rules: restrictAppImports([
        {
          group: ["@/views/**", "**/views/**", "@/layouts/**", "**/layouts/**"],
          message: "features/ 深模块禁止反向依赖 views/ 或 layouts/。",
        },
      ]),
    },
    {
      files: ["apps/*/src/features/*/*.{ts,vue}"],
      rules: restrictAppImports([
        {
          group: ["@/views/**", "**/views/**", "@/layouts/**", "**/layouts/**"],
          message: "features/ 深模块禁止反向依赖 views/ 或 layouts/。",
        },
        {
          group: ["../*/*", "!../*/index", "!../*/index.ts"],
          message:
            "禁止通过相对路径跨特性深层导入兄弟特性私有文件，请经由 @/features/<domain> 导入。",
        },
      ]),
    },
    {
      files: ["packages/shared/src/**/*.ts"],
      rules: {
        "no-restricted-imports": [
          "error",
          {
            paths: [
              { name: "vue", message: "@landfall/shared 必须保持纯 TypeScript，禁止耦合 Vue。" },
              {
                name: "pinia",
                message: "@landfall/shared 必须保持纯 TypeScript，禁止耦合 Pinia。",
              },
              {
                name: "vue-router",
                message: "@landfall/shared 必须保持纯 TypeScript，禁止耦合 vue-router。",
              },
              {
                name: "@landfall/ui",
                message: "@landfall/shared 禁止反向依赖 @landfall/ui。",
              },
            ],
          },
        ],
      },
    },
    {
      files: ["packages/ui/src/**/*.{ts,vue}"],
      rules: {
        "no-restricted-imports": [
          "error",
          {
            paths: [
              {
                name: "@landfall/shared",
                message: "@landfall/ui 必须保持无业务语义，禁止依赖 @landfall/shared。",
              },
              { name: "axios", message: "@landfall/ui 禁止直接发起网络请求。" },
              { name: "pinia", message: "@landfall/ui 禁止耦合应用状态管理。" },
              { name: "vue-router", message: "@landfall/ui 禁止耦合业务路由。" },
            ],
          },
        ],
      },
    },
  ],
});

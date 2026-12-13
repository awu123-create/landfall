FROM node:22-alpine AS build
WORKDIR /workspace/frontend
ENV CI=true \
    VITE_USE_MOCK_FEED=false

RUN npm install -g pnpm@12.23.0

COPY package.json pnpm-lock.yaml pnpm-workspace.yaml tsconfig.base.json ./
COPY packages/shared/package.json packages/shared/package.json
COPY packages/ui/package.json packages/ui/package.json
COPY apps/web-user/package.json apps/web-user/package.json
COPY apps/web-admin/package.json apps/web-admin/package.json

RUN --mount=type=cache,target=/root/.local/share/pnpm/store \
    pnpm install --frozen-lockfile

COPY packages packages
COPY apps apps
RUN pnpm typecheck && pnpm build

FROM nginx:1.27-alpine AS web-user
RUN rm -rf /usr/share/nginx/html/*
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /workspace/frontend/apps/web-user/dist /usr/share/nginx/html
EXPOSE 80

FROM nginx:1.27-alpine AS web-admin
RUN rm -rf /usr/share/nginx/html/*
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /workspace/frontend/apps/web-admin/dist /usr/share/nginx/html
EXPOSE 80

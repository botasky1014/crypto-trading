# syntax=docker/dockerfile:1
# Frontend image (P9-T01, design.md 2: web = Nginx serving the static bundle).
#
#   docker build -t crypto-trading/web:dev web
#   docker buildx build --platform linux/amd64,linux/arm64 ... web     (CI on main, .github/workflows/ci.yml)
#
# The bundle is the same on every platform, so it is built once on the build machine's own platform
# (--platform=$BUILDPLATFORM); the final stage only copies files and needs no emulation.
#
# The VITE_* settings are read at build time. Without build arguments the values of web/.env apply (the local
# development URLs). --build-arg VITE_MODE=k8s takes web/.env.k8s instead (same origin behind Envoy Gateway, P9-T06;
# the image CI pushes); single values can still be overridden with --build-arg VITE_API_BASE_URL=... etc.

# Source: https://hub.docker.com/_/node (checked 2026-12-10; 26.15.0 is the current LTS "lithium",
# tag has linux/amd64 and linux/arm64).
FROM --platform=$BUILDPLATFORM node:26.15.0-alpine3.24 AS build
WORKDIR /web
# pnpm in the version of `packageManager` in package.json, through corepack (Node 25+ no longer ships it).
# Source: https://www.npmjs.com/package/corepack (checked 2026-12-10).
RUN npm install --global corepack@0.36.0 && corepack enable pnpm
COPY package.json pnpm-lock.yaml pnpm-workspace.yaml ./
RUN pnpm install --frozen-lockfile
COPY . .
ARG VITE_MODE=production
ARG VITE_API_BASE_URL
ARG VITE_OIDC_AUTHORITY
ARG VITE_OIDC_CLIENT_ID
# An empty environment variable would override web/.env, so only the build arguments that were given are set.
RUN for name in VITE_API_BASE_URL VITE_OIDC_AUTHORITY VITE_OIDC_CLIENT_ID; do \
      eval "value=\${$name:-}"; [ -n "$value" ] || unset "$name"; \
    done; \
    pnpm build --mode "$VITE_MODE"

# Source: https://hub.docker.com/r/nginxinc/nginx-unprivileged (checked 2026-12-10; stable 1.30, runs as a
# non-root user and listens on 8080; tag has linux/amd64 and linux/arm64).
FROM nginxinc/nginx-unprivileged:1.30.6-alpine-slim
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /web/dist /usr/share/nginx/html
EXPOSE 8080

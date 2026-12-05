# NetGuardian frontend — static Vite build served by unprivileged nginx, which also proxies /api to the gateway.
FROM node:22-alpine AS build
WORKDIR /src
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
# The production image always talks to the real gateway: the mock API is never bundled.
ENV VITE_USE_MOCKS=false
RUN npm run build

FROM nginxinc/nginx-unprivileged:1.27-alpine AS runtime
COPY nginx/default.conf.template /etc/nginx/templates/default.conf.template
COPY --from=build /src/dist /usr/share/nginx/html
# Upstream for /api; the template is rendered by the image's entrypoint (envsubst).
ENV GATEWAY_URL=http://api-gateway:8080
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=3s --start-period=5s --retries=5 \
  CMD wget -q -O /dev/null http://127.0.0.1:8080/healthz || exit 1

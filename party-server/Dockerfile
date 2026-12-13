FROM node:24-alpine AS dependencies
WORKDIR /party
COPY package.json package-lock.json ./
RUN npm ci --omit=dev --ignore-scripts --no-audit --no-fund

FROM alpine:3.23
COPY --from=dependencies /usr/local/bin/node /usr/local/bin/node
RUN apk add --no-cache libstdc++
WORKDIR /party
COPY --from=dependencies /party/node_modules ./node_modules
COPY room.mjs ./
ENV HOST=0.0.0.0
USER 65534:65534
EXPOSE 8787
HEALTHCHECK --interval=30s --timeout=3s CMD wget -q -O /dev/null http://127.0.0.1:8787/healthz || exit 1
CMD ["node", "room.mjs"]

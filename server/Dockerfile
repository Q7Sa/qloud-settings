FROM node:22-alpine AS builder
WORKDIR /app
COPY shared ./shared
COPY server ./server
RUN cd shared && npm ci && npm run build
RUN cd server && npm ci && npm run build

FROM node:22-alpine
WORKDIR /app/server
ENV NODE_ENV=production
COPY --from=builder /app/shared/package.json ../shared/package.json
COPY --from=builder /app/shared/dist ../shared/dist
COPY --from=builder /app/shared/node_modules ../shared/node_modules
COPY --from=builder /app/server/package.json ./package.json
COPY --from=builder /app/server/dist ./dist
COPY --from=builder /app/server/migrations ./migrations
COPY --from=builder /app/server/node_modules ./node_modules
# The server reads the shared key registry at ../../registry relative to dist/.
COPY registry/options-keys.json /app/registry/options-keys.json
USER node
EXPOSE 3000
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD wget -qO- http://127.0.0.1:3000/healthz || exit 1
CMD ["node", "dist/index.js"]

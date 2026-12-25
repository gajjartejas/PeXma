# Build from the repository root: docker build -f web/Dockerfile .
FROM node:24-alpine AS build
WORKDIR /app
COPY web/package.json web/package-lock.json ./
# No package needs its install script: SQLite comes with a ready-made Alpine binary.
RUN npm ci --ignore-scripts --no-audit --no-fund
COPY web/tsconfig.json web/tsconfig.build.json ./
COPY web/scripts ./scripts
COPY web/src ./src
RUN npm run build && npm prune --omit=dev --ignore-scripts \
    && cd node_modules/better-sqlite3 && rm -rf deps src \
    && find prebuilds -type f ! -name "linuxmusl-$(node -p process.arch).node" -delete

FROM node:24-alpine
RUN rm -rf /usr/local/lib/node_modules /usr/local/bin/npm /usr/local/bin/npx /opt/yarn* \
    && mkdir /data && chown node:node /data \
    && apk add --no-cache libheif-tools # Makes the JPEG copies of HEIC photos.
WORKDIR /app
ENV NODE_ENV=production DATA_DIR=/data MIGRATIONS_DIR=/app/database PORT=3000 \
    NODE_OPTIONS="--max-old-space-size=288 --max-semi-space-size=2"
COPY --from=build /app/package.json ./
COPY --from=build /app/node_modules ./node_modules
COPY --from=build /app/dist ./dist
COPY database/*.sql ./database/
USER node
VOLUME /data
EXPOSE 3000
HEALTHCHECK --interval=30s --timeout=4s --start-period=10s \
    CMD wget -qO- http://127.0.0.1:3000/healthz | grep -q ok
CMD ["node", "dist/main.js"]

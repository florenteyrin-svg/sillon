# Sillon, all in one container: Sillon + à la carte (Apple Music) + à la carte's Apple sign-in helper.
# Built by GitHub Actions and published ready to use: nothing is built on the server.

# ---- Sillon (Go) ----
FROM golang:1.26-alpine AS sillon-build
WORKDIR /src
COPY server/go.mod server/go.sum ./
RUN go mod download
COPY server/ ./
ARG VERSION=dev
RUN CGO_ENABLED=0 go build -trimpath -ldflags "-s -w -X main.version=${VERSION}" -o /out/sillon ./cmd/sillon

# ---- à la carte: Apple sign-in helper ----
FROM golang:1.24-alpine AS supervisor-build
WORKDIR /src
COPY alacarte/wrapper/supervisor/ .
RUN CGO_ENABLED=0 go build -ldflags="-s -w" -o /supervisor .

# The Android runtime files (~116 MB, unchanged) come from à la carte's repository at a fixed commit
FROM alpine:3.22 AS rootfs-fetch
ARG ALACARTE_ROOTFS_COMMIT=5c3f06bca33d0062cc31df331a176ec37a4ed345
RUN apk add --no-cache git \
  && git init -q /src && cd /src \
  && git remote add origin https://github.com/norifm/alacarte.git \
  && git config core.sparseCheckout true \
  && echo "wrapper/rootfs/" > .git/info/sparse-checkout \
  && git fetch -q --depth 1 origin "$ALACARTE_ROOTFS_COMMIT" \
  && git checkout -q FETCH_HEAD \
  && test -d wrapper/rootfs/system/lib64

# Same Ubuntu as the final image, so the helper libraries match its C library
FROM ubuntu:24.04 AS wrapper-build
RUN apt-get update && apt-get install -y --no-install-recommends gcc libc6-dev && rm -rf /var/lib/apt/lists/*
COPY --from=rootfs-fetch /src/wrapper/rootfs /app/rootfs
COPY alacarte/wrapper/rootfs /app/rootfs
COPY alacarte/wrapper/wrapper /app/wrapper
COPY alacarte/wrapper/preload_host.c alacarte/wrapper/preload_libdl_stub.c alacarte/wrapper/wrapper_login_fix.c /app/
RUN gcc -shared -fPIC -O2 -Wl,-soname,libwrapper_login_fix.so -o /app/libwrapper_login_fix.so /app/preload_host.c \
  && mkdir -p /app/rootfs/app \
  && gcc -shared -fPIC -nostdlib -Wl,--hash-style=sysv -Wl,-soname,libdl.so -o /tmp/libdl.so /app/preload_libdl_stub.c \
  && gcc -shared -fPIC -O2 -nostdlib -fno-stack-protector -fno-builtin -fno-asynchronous-unwind-tables -Wl,--hash-style=sysv \
      -Wl,-soname,libwrapper_login_fix.so -L/app/rootfs/system/lib64 -L/tmp \
      -o /app/rootfs/app/libwrapper_login_fix.so /app/wrapper_login_fix.c -Wl,--no-as-needed -lc -ldl \
  && chmod +x /app/wrapper \
  && rm /app/*.c

# ---- à la carte: web app (Node) ----
FROM node:22-bookworm-slim AS frontend-build
WORKDIR /app/frontend
COPY alacarte/frontend/package*.json ./
RUN npm install --no-audit --no-fund
COPY alacarte/frontend ./
RUN npm run build

FROM node:22-bookworm-slim AS node-build
WORKDIR /app
COPY alacarte/backend/package*.json ./
RUN npm install --omit=dev --no-audit --no-fund
COPY alacarte/backend/server.mjs ./
COPY alacarte/backend/routes ./routes
COPY alacarte/backend/lib ./lib
COPY alacarte/backend/scripts ./scripts
COPY --from=frontend-build /app/backend/public ./public

FROM node:22-bookworm-slim AS node-runtime

# ---- final image: à la carte's base (apple-music-dl, MP4Box, Ubuntu 24.04), pinned like à la carte does ----
FROM ghcr.io/zhaarey/apple-music-downloader@sha256:e9364425b5034bdb55414672992bd369b65c9542832eac6de97b9d6994feecf3

ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates musl tini curl tzdata \
  && (command -v ffmpeg >/dev/null || apt-get install -y --no-install-recommends ffmpeg) \
  && rm -rf /var/lib/apt/lists/*

# Clips: mp4decrypt (Bento4)
RUN (apt-get update && apt-get install -y --no-install-recommends bento4) || true; \
    if ! command -v mp4decrypt >/dev/null 2>&1; then \
      apt-get update && apt-get install -y --no-install-recommends unzip && \
      curl -fsSL -o /tmp/bento4.zip https://www.bok.net/Bento4/binaries/Bento4-SDK-1-6-0-641.x86_64-unknown-linux.zip && \
      unzip -o -j /tmp/bento4.zip '*/bin/mp4decrypt' -d /usr/local/bin && \
      chmod +x /usr/local/bin/mp4decrypt && rm -f /tmp/bento4.zip; \
    fi; \
    rm -rf /var/lib/apt/lists/*; \
    command -v mp4decrypt

COPY --from=node-runtime /usr/local/bin/node /usr/local/bin/node
COPY --from=node-runtime /usr/local/lib/node_modules /usr/local/lib/node_modules
COPY --from=node-build /app /alacarte
COPY --from=wrapper-build /app /app
COPY --from=supervisor-build /supervisor /app/supervisor
COPY --from=sillon-build /out/sillon /usr/local/bin/sillon
COPY docker/start.sh /start.sh

# Checked at build time, so a broken image is never published
RUN MP4Box -version 2>&1 | grep -q 'GPAC version' \
  && command -v ffmpeg && command -v ffprobe \
  && node --version \
  && test -x /usr/local/bin/sillon && test -x /app/supervisor \
  && { rc=0; timeout 10 apple-music-dl --help >/dev/null 2>&1 || rc=$?; [ "$rc" != "127" ]; }

ENV SILLON_MUSIC_DIR=/music \
    SILLON_DATA_DIR=/data \
    SILLON_CACHE_DIR=/cache \
    SILLON_LISTEN=:4747 \
    TZ=Europe/Paris
EXPOSE 4747
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s CMD curl -fsS http://127.0.0.1:4747/api/health >/dev/null || exit 1
ENTRYPOINT ["/usr/bin/tini", "-g", "--", "/start.sh"]

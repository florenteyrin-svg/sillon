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

# ---- atracdenc: ATRAC3 encoder for MiniDisc LP2 / LP4 (LGPL-2.1), pinned commit ----
FROM ubuntu:24.04 AS atracdenc-build
ARG ATRACDENC_COMMIT=cb170709f836cb43dc0312455188c791159d81dc
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates git cmake make g++ libsndfile1-dev \
  && rm -rf /var/lib/apt/lists/* \
  && git init -q /src && cd /src \
  && git remote add origin https://github.com/dcherednik/atracdenc.git \
  && git fetch -q --depth 1 origin "$ATRACDENC_COMMIT" && git checkout -q FETCH_HEAD \
  && git submodule update --init --recursive --depth 1 \
  && cmake -S . -B build -DCMAKE_BUILD_TYPE=Release -DATRACDENC_PCM_IO_BACKEND=libsndfile \
  && cmake --build build -j"$(nproc)" --target atracdenc \
  && install -m 755 build/src/atracdenc /out-atracdenc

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
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates musl tini curl tzdata libsndfile1 \
  && (command -v ffmpeg >/dev/null || apt-get install -y --no-install-recommends ffmpeg) \
  && rm -rf /var/lib/apt/lists/*

# DJ mix: listens to the songs (numpy, scipy) and bends their tempo (rubberband)
RUN apt-get update && apt-get install -y --no-install-recommends python3 python3-numpy python3-scipy rubberband-cli \
  && rm -rf /var/lib/apt/lists/*
# Demucs takes the voices apart (PyTorch for the processor only). Its model is fetched by Sillon on the server itself
RUN apt-get update && apt-get install -y --no-install-recommends python3-pip \
  && pip3 install --no-cache-dir --target /dj/lib --index-url https://download.pytorch.org/whl/cpu "torch==2.9.1+cpu" \
  && pip3 install --no-cache-dir --target /dj/lib --no-deps "demucs==4.1.0" "einops==0.8.2" "julius==0.2.8" "tqdm==4.70.2" "PyYAML==6.0.5" \
  && rm -rf /dj/lib/numpy /dj/lib/numpy-* /dj/lib/numpy.libs /dj/lib/torch/include /dj/lib/torch/share /dj/lib/torch/test /dj/lib/torch/bin/*test* \
  && find /dj/lib -name '*.a' -delete \
  && apt-get purge -y python3-pip && apt-get autoremove -y && rm -rf /var/lib/apt/lists/* \
  && command -v python3 rubberband && python3 -c "import numpy, scipy.signal"
COPY dj/sillon_dj.py /dj/sillon_dj.py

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
# Clips served in the clear (no key): copied instead of failing (see the script).
# Kept out of PATH: only clip downloads see it (alacarte adds the folder), so amdp skips the
# music videos inside albums ("mp4decrypt is not found, skip MV dl") instead of failing the album.
COPY docker/mp4decrypt-shim.sh /tmp/mp4decrypt-shim.sh
RUN real="$(command -v mp4decrypt)" && mv "$real" /usr/local/lib/mp4decrypt.real && \
    mkdir -p /usr/local/lib/sillon-mv && \
    install -m 755 /tmp/mp4decrypt-shim.sh /usr/local/lib/sillon-mv/mp4decrypt && rm /tmp/mp4decrypt-shim.sh && \
    ! command -v mp4decrypt && \
    (/usr/local/lib/mp4decrypt.real 2>&1 | head -1 || true)

COPY --from=node-runtime /usr/local/bin/node /usr/local/bin/node
COPY --from=node-runtime /usr/local/lib/node_modules /usr/local/lib/node_modules
COPY --from=node-build /app /alacarte
COPY --from=wrapper-build /app /app
COPY --from=supervisor-build /supervisor /app/supervisor
COPY --from=sillon-build /out/sillon /usr/local/bin/sillon
COPY --from=atracdenc-build /out-atracdenc /usr/local/bin/atracdenc
COPY docker/start.sh /start.sh

# Checked at build time, so a broken image is never published
RUN MP4Box -version 2>&1 | grep -q 'GPAC version' \
  && command -v ffmpeg && command -v ffprobe \
  && node --version \
  && test -x /usr/local/bin/sillon && test -x /app/supervisor \
  && ffmpeg -v error -f lavfi -i "sine=f=440:d=2" -ar 44100 -ac 2 -c:a pcm_s16le /tmp/md.wav \
  && atracdenc -e atrac3 --container raw -i /tmp/md.wav -o /tmp/md2.raw >/dev/null \
  && atracdenc -e atrac3_lp4 --container raw -i /tmp/md.wav -o /tmp/md4.raw >/dev/null \
  && s2=$(stat -c %s /tmp/md2.raw) && s4=$(stat -c %s /tmp/md4.raw) && echo "atracdenc LP2 $s2 LP4 $s4" \
  && [ "$s2" -gt 0 ] && [ $((s2 % 384)) -eq 0 ] && [ "$s4" -gt 0 ] && [ $((s4 % 192)) -eq 0 ] \
  && rm -f /tmp/md.wav /tmp/md2.raw /tmp/md4.raw \
  && for f in 120 126; do ffmpeg -v error -f lavfi -i "aevalsrc='sin(2*PI*60*t)*exp(-12*mod(t,60/$f))+0.3*(random(0)-0.5)*exp(-40*mod(t,60/$f))':d=70:s=44100" -ac 2 /tmp/dj$f.flac || exit 1; done \
  && python3 /dj/sillon_dj.py render /tmp/dj120.flac /tmp/dj126.flac /tmp/dj.flac | tee /dev/stderr | grep '"glide"' | grep -q '"voices": "off' \
  && mkdir /tmp/djmodel && curl -fsSL --retry 3 -o /tmp/djmodel/955717e8-8726e21a.th https://dl.fbaipublicfiles.com/demucs/hybrid_transformer/955717e8-8726e21a.th \
  && SILLON_DJ_MODEL=/tmp/djmodel python3 /dj/sillon_dj.py render /tmp/dj120.flac /tmp/dj126.flac /tmp/dj.flac | tee /dev/stderr | grep '"glide"' | grep -q '"voices": "apart"' \
  && rm -rf /tmp/dj*.flac /tmp/djmodel \
  && { rc=0; timeout 10 apple-music-dl --help >/dev/null 2>&1 || rc=$?; [ "$rc" != "127" ]; }

ENV SILLON_MUSIC_DIR=/music \
    SILLON_DATA_DIR=/data \
    SILLON_CACHE_DIR=/cache \
    SILLON_LISTEN=:4747 \
    TZ=Europe/Paris
EXPOSE 4747
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s CMD curl -fsS http://127.0.0.1:4747/api/health >/dev/null || exit 1
ENTRYPOINT ["/usr/bin/tini", "-g", "--", "/start.sh"]

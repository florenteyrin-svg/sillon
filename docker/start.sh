#!/bin/bash
# Sillon all-in-one: the three programs of the container, each started again if it stops.
#   1. à la carte's Apple sign-in helper (wrapper + its supervisor)
#   2. à la carte (Apple Music search, downloads, streams)        — inside only, on 127.0.0.1:7373
#   3. Sillon (library, apps, Subsonic / Music Assistant)          — port 4747
set -u

mkdir -p /app/rootfs/etc /app/rootfs/data /config /supervisor-secret /data /cache
cp /etc/resolv.conf /app/rootfs/etc/resolv.conf

keep() { # name, command...: runs it again 3 s after it stops
  local name=$1; shift
  while true; do
    "$@"
    echo "[$name] stopped (code $?), starting again in 3 s"
    sleep 3
  done
}

(cd /app && keep apple-signin env \
  LD_PRELOAD=/app/libwrapper_login_fix.so \
  SUPERVISOR_HOST=127.0.0.1 \
  SUPERVISOR_TOKEN_FILE=/supervisor-secret/token \
  /app/supervisor -H 127.0.0.1) &

(cd /alacarte && keep alacarte env \
  PORT=7373 \
  AMDL_WRAPPER_HOST=127.0.0.1 \
  AMDL_WRAPPER_DECRYPT_PORT=10020 \
  AMDL_WRAPPER_M3U8_PORT=20020 \
  AMDL_WRAPPER_ACCOUNT_PORT=30020 \
  AMDL_WRAPPER_SUPERVISOR_PORT=40020 \
  AMDL_SUPERVISOR_TOKEN_FILE=/supervisor-secret/token \
  AMDL_MUSIC_PATH=/music \
  AMDL_CONFIG_DIR=/config \
  AMDL_STREAM_CACHE=/cache \
  AUTH_DISABLED=false \
  TRUST_PROXY=loopback \
  node server.mjs) &

keep sillon env ALACARTE_URL=http://127.0.0.1:7373 /usr/local/bin/sillon &

wait

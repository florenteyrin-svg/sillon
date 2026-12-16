#!/bin/sh
# mp4decrypt as amdp calls it for music videos: mp4decrypt --key <KID:KEY> <in> <out>
# Some clips (often old SD ones) are served by Apple in the clear: amdp then has no key and passes an
# empty or broken one, which mp4decrypt rejects ("invalid argument for --key option"). Without a usable key
# and with an unencrypted input, the file is simply copied; anything else goes to the real mp4decrypt.
REAL=/usr/local/lib/mp4decrypt.real
key=""
prev=""
for a in "$@"; do
  [ "$prev" = "--key" ] && key="$a"
  prev="$a"
done
if [ $# -lt 2 ] || printf '%s' "$key" | grep -Eq '^[0-9A-Fa-f]+:[0-9A-Fa-f]{32}$'; then
  exec "$REAL" "$@"
fi
eval in=\${$(($# - 1))}
eval out=\${$#}
log() { (echo "[mp4decrypt-shim] $*" > /proc/1/fd/1) 2>/dev/null || true; }
# An encrypted track says so in its header (encv / enca sample entries)
if head -c 4000000 "$in" | grep -a -q -e encv -e enca; then
  log "no usable key ('$key') for an encrypted file"
  echo "mp4decrypt: no usable key for an encrypted video" >&2
  exit 1
fi
info="$(ffprobe -v error -show_entries format=format_name:stream=codec_type,codec_name -of compact "$in" 2>&1 | tr '\n' ' ')"
log "clear file, no key ('$key'): $info"
# Rewritten as a plain MP4 (the segments may be MPEG-TS, or fragments MP4Box will not take): same audio and
# video, nothing re-encoded. If ffmpeg cannot, the file is copied as it is.
tmp="$out.shim.mp4"
if ffmpeg -nostdin -y -v error -i "$in" -map 0 -c copy -bsf:a aac_adtstoasc -f mp4 "$tmp" 2>/tmp/mp4decrypt-shim.err; then
  mv -f "$tmp" "$out"
  log "rewritten as MP4"
else
  log "ffmpeg: $(tail -n 2 /tmp/mp4decrypt-shim.err | tr '\n' ' ') - copied as is"
  rm -f "$tmp"
  cp "$in" "$out"
fi

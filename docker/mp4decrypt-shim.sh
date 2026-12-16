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
# An encrypted track says so in its header (encv / enca sample entries)
if head -c 4000000 "$in" | grep -a -q -e encv -e enca; then
  echo "mp4decrypt: no usable key for an encrypted video" >&2
  exit 1
fi
cp "$in" "$out"

mkdir -p lib shots data cache
SILLON_MUSIC_DIR=$PWD/lib SILLON_DATA_DIR=$PWD/data SILLON_CACHE_DIR=$PWD/cache SILLON_LISTEN=:4799 SILLON_ADMIN_USER=test SILLON_ADMIN_PASSWORD=testtest nohup ./srv > srv.log 2>&1 &
xcrun simctl list runtimes | grep -i tvos
T=$(xcrun simctl create tv com.apple.CoreSimulator.SimDeviceType.Apple-TV-1080p) || exit 1
xcrun simctl bootstatus $T -b | tail -1
KEY=$(curl -s -u test:testtest localhost:4799/api/me | python3 -c 'import json,sys;print(json.load(sys.stdin)["apiKey"])')
xcrun simctl install $T tvos/build/Debug-appletvsimulator/Sillon.app
shot(){ # theme screen wait
  xcrun simctl terminate $T app.sillon.tv 2>/dev/null; sleep 3
  xcrun simctl launch $T app.sillon.tv -server http://localhost:4799 -user test -apiKey $KEY -shot $2 -theme $1 > /dev/null
  sleep ${3:-7}; xcrun simctl spawn $T launchctl list | grep -q app.sillon.tv || echo "note: $1 $2 not running"; xcrun simctl io $T screenshot --type=jpeg "shots/$1-$2.jpg" > /dev/null 2>&1
}
mkdir -p data/artists; i=0; for id in $(curl -s "localhost:4799/rest/getArtists?f=json&c=x&v=1.16.1&apiKey=$KEY" | python3 -c 'import json,sys
for x in json.load(sys.stdin)["subsonic-response"]["artists"]["index"]:
  for a in x["artist"]: print(a["id"])'); do cp "$(ls -d "$PWD/lib/Mes FLAC/Albums/"*/cover.jpg | sed -n $((i%5+1))p)" data/artists/$id.jpg; i=$((i+1)); done
shot salon home 20; shot salon search 9; shot jukebox search 9; shot pochette search 9; shot jazz artist; shot velours artist; shot classic spectre 14; shot cassette album; shot jazz themes; shot jukebox play-x 9
xcrun simctl spawn $T defaults write app.sillon.tv playerLyrics -bool true; shot classic play-paroles 12
xcrun simctl spawn $T log show --last 10m --predicate 'process == "Sillon"' 2>/dev/null | grep -iE "fatal|crash|font" | head
for f in ~/Library/Logs/DiagnosticReports/Sillon*; do [ -f "$f" ] && cp "$f" shots/; done
true

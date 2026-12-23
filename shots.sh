mkdir -p lib shots data cache
SILLON_MUSIC_DIR=$PWD/lib SILLON_DATA_DIR=$PWD/data SILLON_CACHE_DIR=$PWD/cache SILLON_LISTEN=:4799 SILLON_ADMIN_USER=test SILLON_ADMIN_PASSWORD=testtest nohup ./srv > srv.log 2>&1 &
xcrun simctl list runtimes | grep -i tvos
T=$(xcrun simctl create tv com.apple.CoreSimulator.SimDeviceType.Apple-TV-1080p) || exit 1
xcrun simctl bootstatus $T -b | tail -1
KEY=$(curl -s -u test:testtest localhost:4799/api/me | python3 -c 'import json,sys;print(json.load(sys.stdin)["apiKey"])')
xcrun simctl install $T tvos/build/Debug-appletvsimulator/Sillon.app
shot(){ # theme screen wait
  curl -s -o /dev/null -X PUT -H "Content-Type: application/json" -d "{\"theme\":\"$1\"}" "localhost:4799/api/look?apiKey=$KEY"
  xcrun simctl terminate $T app.sillon.tv 2>/dev/null; sleep 3
  xcrun simctl launch $T app.sillon.tv -server http://localhost:4799 -user test -apiKey $KEY -shot $2 -theme $1 > /dev/null
  sleep ${3:-7}; xcrun simctl spawn $T launchctl list | grep -q app.sillon.tv || echo "note: $1 $2 not running"; xcrun simctl io $T screenshot --type=jpeg "shots/$1-$2.jpg" > /dev/null 2>&1
}
shot salon home 20; shot jukebox albums; shot pochette albums; shot jazz album; shot velours playlists; shot studio atmos; shot cassette home; shot cassette artists; shot jazz themes; shot jukebox play-cd 9
curl -s "localhost:4799/api/look?apiKey=$KEY"
xcrun simctl spawn $T log show --last 10m --predicate 'process == "Sillon"' 2>/dev/null | grep -iE "fatal|crash|font" | head
for f in ~/Library/Logs/DiagnosticReports/Sillon*; do [ -f "$f" ] && cp "$f" shots/; done
true

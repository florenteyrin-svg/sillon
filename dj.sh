mkdir -p shots data cache; export PATH=$PATH:$ANDROID_HOME/platform-tools
SILLON_DJ_SCRIPT=$PWD/slow.py SILLON_MUSIC_DIR=$PWD/lib SILLON_DATA_DIR=$PWD/data SILLON_CACHE_DIR=$PWD/cache SILLON_LISTEN=:4799 SILLON_ADMIN_USER=test SILLON_ADMIN_PASSWORD=testtest nohup ./srv > shots/srv.log 2>&1 & disown
sleep 6
KEY=$(curl -s -u test:testtest localhost:4799/api/me | python3 -c 'import json,sys;print(json.load(sys.stdin)["apiKey"])')
snap(){ adb exec-out screencap -p > shots/$1.png; }
c(){ echo "## $*"; adb shell log -t DJT "CMD $*"; adb shell am broadcast -a sillon.djt --es c "$1" --el v "${2:-0}" >/dev/null; sleep 2; }
adb root; sleep 4; adb wait-for-device; adb logcat -G 16M; adb logcat -c
adb shell settings put global hide_error_dialogs 1; adb shell svc power stayon true
adb install -r android/app/build/outputs/apk/release/app-release.apk
adb shell pm grant app.sillon android.permission.POST_NOTIFICATIONS; adb shell pm grant app.sillon android.permission.RECORD_AUDIO
printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?><map><string name="server">http://10.0.2.2:4799</string><string name="user">test</string><string name="apiKey">%s</string><boolean name="djMix" value="true"/></map>' $KEY > p.xml
U=$(adb shell stat -c %u /data/data/app.sillon); adb shell mkdir -p /data/data/app.sillon/shared_prefs
adb push p.xml /data/data/app.sillon/shared_prefs/sillon.xml
adb shell "chown -R $U:$U /data/data/app.sillon/shared_prefs; restorecon -R /data/data/app.sillon"
adb shell am start -n app.sillon/.ui.MainActivity >/dev/null; sleep 25

b(){ c "$@"; }
st(){ c state; }
wait_mix(){ for k in $(seq 1 40); do adb logcat -d -s DJT | grep "QUEUE" | tail -1 | grep -q "$1" && { echo "pret apres $k"; return; }; sleep 1; done; echo "PAS PRET $1"; adb logcat -d -s DJT | grep QUEUE | tail -2; }
play(){ echo "## play $*"; adb shell log -t DJT "CMD play $*"; adb shell am broadcast -a sillon.djt --es c play --es o "$1" --es m "${2:-1}" >/dev/null; }
adb shell mkdir -p /data/data/app.sillon/files; adb shell chmod 777 /data/data/app.sillon/files

for f in cinq trois quatre un; do adb shell log -t DJT "PHASE $f"; play $f,six,deux; wait_mix "\*$f>"; sleep 2; c end 7000; sleep 11; st; done
adb shell log -t DJT "PHASE 4"; play quatre,cinq,un,trois; wait_mix '\*quatre> cinq<>'; c end 6000; sleep 10; st; sleep 3; c end 6000; sleep 10; st
# 5: an album is never mixed
adb shell log -t DJT "PHASE 5"; play un,deux,six 0; sleep 12; st
adb logcat -d -s DJT | grep -v " p [0-9]" > shots/log.txt; adb logcat -d -s DJT > shots/full.txt
adb logcat -d | grep -E "AndroidRuntime|FATAL|Sillon  :" | head -20
mkdir -p pcm; for f in $(adb shell ls /data/data/app.sillon/files | grep pcm- | tr -d '\r'); do adb pull -q /data/data/app.sillon/files/$f pcm/ >/dev/null; done; ls -l pcm
cp -r data/dj/mix shots/ways 2>/dev/null; ls data/dj data/dj/mix
python3 gaps.py shots/full.txt; KEY=$KEY python3 verify.py | tee shots/verify.txt; grep -E "CONFIG|FLUSH|PHASE|NEW AUDIO|ETAT|ERREUR|UNDERRUN|CHANGE|SINK|STATE|CMD|PCM|QUEUE" shots/log.txt | cut -c1-230; echo FINI; true

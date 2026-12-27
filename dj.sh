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
# 1: the mix gets ready while the first song plays; then each change of song heard
play un,deux,trois,quatre,cinq,six; wait_mix '\*un>'; sleep 4; st; c end 9000; sleep 13; st
for k in 1 2 3; do sleep 6; c end 9000; sleep 13; st; done
# 2: the queue changes while the song playing already has its cut; mix off and on
adb shell log -t DJT "PHASE 2"; play six,un,deux,cinq; wait_mix '\*six>'; sleep 3; c removenext; sleep 5; st; wait_mix '\*six>'; c off; sleep 3; st; c on; sleep 4; st; c end 9000; sleep 13; st
# 3: from each kind of file
for f in trois quatre cinq; do adb shell log -t DJT "PHASE 3 $f"; play $f,un,deux; wait_mix "\*$f>"; sleep 2; c end 8000; sleep 12; st; done
# 4: taken back in the last seconds
adb shell log -t DJT "PHASE 4"; play un,deux,six; wait_mix '\*un>'; c end 2500; sleep 0; c removenext; sleep 6; st
# 5: an album is never mixed
adb shell log -t DJT "PHASE 5"; play un,deux,six 0; sleep 12; st
adb logcat -d -s DJT | grep -v " p [0-9]" > shots/log.txt; adb logcat -d -s DJT > shots/full.txt
adb logcat -d | grep -E "AndroidRuntime|FATAL|Sillon  :" | head -20
mkdir -p pcm; for f in $(adb shell ls /data/data/app.sillon/files | grep pcm- | tr -d '\r'); do adb pull -q /data/data/app.sillon/files/$f pcm/ >/dev/null; done; ls -l pcm
cp -r data/dj/mix shots/ways 2>/dev/null; ls data/dj data/dj/mix
KEY=$KEY python3 verify.py | tee shots/verify.txt; grep -E "CONFIG|FLUSH|PHASE|NEW AUDIO|ETAT|ERREUR|UNDERRUN|CHANGE|SINK|STATE|CMD|PCM|QUEUE" shots/log.txt | cut -c1-230; echo FINI; true

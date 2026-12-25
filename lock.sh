mkdir -p shots data cache; export PATH=$PATH:$ANDROID_HOME/platform-tools
SILLON_MUSIC_DIR=$PWD/lib SILLON_DATA_DIR=$PWD/data SILLON_CACHE_DIR=$PWD/cache SILLON_LISTEN=:4799 SILLON_ADMIN_USER=test SILLON_ADMIN_PASSWORD=testtest nohup ./srv > shots/srv.log 2>&1 & disown
sleep 6
KEY=$(curl -s -u test:testtest localhost:4799/api/me | python3 -c 'import json,sys;print(json.load(sys.stdin)["apiKey"])')
snap(){ adb exec-out screencap -p > shots/$1.png; }
has(){ adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb exec-out cat /sdcard/u.xml > u.xml; }
tap(){ has; python3 - "$1" <<'P' > pos
import re,sys
t=open('u.xml',encoding='utf8',errors='replace').read()
for n in re.findall(r'<node [^>]*>',t):
    a=dict(re.findall(r'([\w-]+)="([^"]*)"',n))
    if re.search(sys.argv[1],a.get('text','')+'|'+a.get('content-desc',''),re.I):
        x0,y0,x1,y1=map(int,re.findall(r'\d+',a['bounds'])); print((x0+x1)//2,(y0+y1)//2); break
P
if [ -s pos ]; then echo "tap $1: $(cat pos)"; adb shell input tap $(cat pos); else echo "PAS TROUVE $1"; python3 -c "
import re;print([a for a in re.findall(r'(?:text|content-desc)=\"([^\"]+)\"',open('u.xml',errors='replace').read())][:40])"; fi; sleep 2; }
play(){ adb shell "am start -a android.media.action.MEDIA_PLAY_FROM_SEARCH -n app.sillon/.ui.MainActivity --es query '$1'" > /dev/null; sleep 6; }
lockon(){ adb shell input keyevent KEYCODE_SLEEP; sleep 2; adb shell input keyevent KEYCODE_WAKEUP; sleep 3; }
unlock(){ adb shell wm dismiss-keyguard; sleep 2; adb shell input keyevent KEYCODE_HOME; sleep 2; }
adb root; sleep 4; adb wait-for-device; adb logcat -c
adb shell settings put global hide_error_dialogs 1; adb shell locksettings set-disabled false; adb shell svc power stayon false; adb shell settings put system screen_off_timeout 600000
adb install -r android/app/build/outputs/apk/release/app-release.apk
adb shell pm grant app.sillon android.permission.POST_NOTIFICATIONS; adb shell pm grant app.sillon android.permission.RECORD_AUDIO
printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?><map><string name="server">http://10.0.2.2:4799</string><string name="user">test</string><string name="apiKey">%s</string></map>' $KEY > p.xml
U=$(adb shell stat -c %u /data/data/app.sillon); adb shell mkdir -p /data/data/app.sillon/shared_prefs /data/data/app.sillon/files
adb push p.xml /data/data/app.sillon/shared_prefs/sillon.xml; adb push photo.jpg /data/data/app.sillon/files/lock_photo.jpg
adb shell "chown -R $U:$U /data/data/app.sillon/shared_prefs /data/data/app.sillon/files; restorecon -R /data/data/app.sillon"
adb shell am start -n app.sillon/.ui.MainActivity >/dev/null; sleep 10; snap 00-app
sleep 25
has; grep -q responding u.xml && tap '^wait'
adb shell svc power stayon true; tap '^Réglages$'; for n in 1 2 3 4 5; do has; grep -q "écran verrouillé" u.xml && break; adb shell input swipe 700 2200 700 1300 400; sleep 1; done; tap "Pochette sur l.écran verrouillé"; sleep 3; snap 30-reglage
tap '^Afficher la pochette'; sleep 3; snap 31-active; tap '^Essayer la pochette'; sleep 5; snap 32-apercu; adb shell input keyevent KEYCODE_BACK; sleep 3; snap 33-retour
tap '^OK$'; play "Nuit orange"; sleep 10; adb shell input keyevent KEYCODE_MEDIA_PAUSE; sleep 5; adb shell input keyevent KEYCODE_MEDIA_PLAY; sleep 9; adb exec-out cat /data/system/users/0/wallpaper_lock_orig > shots/courte.jpg; adb shell input keyevent KEYCODE_MEDIA_PAUSE; sleep 15; adb exec-out cat /data/system/users/0/wallpaper_lock_orig > shots/longue.jpg
adb logcat -d | grep -E "SillonLock|AndroidRuntime: (FATAL|Process|java)|FATAL|app.sillon.*(Exception|Error)" | head -30; true

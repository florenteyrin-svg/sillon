mkdir -p shots data cache; export PATH=$PATH:$ANDROID_HOME/platform-tools
SILLON_MUSIC_DIR=$PWD/lib SILLON_DATA_DIR=$PWD/data SILLON_CACHE_DIR=$PWD/cache SILLON_LISTEN=:4799 SILLON_ADMIN_USER=test SILLON_ADMIN_PASSWORD=testtest nohup ./srv > shots/srv.log 2>&1 &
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
adb shell locksettings set-disabled false; adb shell svc power stayon false; adb shell settings put system screen_off_timeout 600000
adb install -r android/app/build/outputs/apk/release/app-release.apk
adb shell pm grant app.sillon android.permission.POST_NOTIFICATIONS; adb shell pm grant app.sillon android.permission.RECORD_AUDIO
printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?><map><string name="server">http://10.0.2.2:4799</string><string name="user">test</string><string name="apiKey">%s</string></map>' $KEY > p.xml
U=$(adb shell stat -c %u /data/data/app.sillon); adb shell mkdir -p /data/data/app.sillon/shared_prefs /data/data/app.sillon/files
adb push p.xml /data/data/app.sillon/shared_prefs/sillon.xml; adb push photo.jpg /data/data/app.sillon/files/lock_photo.jpg
adb shell "chown -R $U:$U /data/data/app.sillon/shared_prefs /data/data/app.sillon/files; restorecon -R /data/data/app.sillon"
adb shell am start -n app.sillon/.ui.MainActivity >/dev/null; sleep 10; snap 00-app
adb shell am start -a android.service.wallpaper.CHANGE_LIVE_WALLPAPER --ecn android.service.wallpaper.extra.LIVE_WALLPAPER_COMPONENT app.sillon/app.sillon.lock.LockWallpaper; sleep 5; snap 01-apercu
tap 'set wallpaper|set$|apply|done'; snap 02-choix; tap 'lock screen( only)?$|home and lock|home screen and lock'; sleep 3; snap 03-apres
adb shell dumpsys wallpaper | grep -E "mWallpaperComponent|mWhich|which|User 0|System wall|Lock wall" | head -20
unlock; lockon; snap 10-verrou-sans-musique; unlock; snap 11-accueil
wake(){ adb shell input keyevent KEYCODE_SLEEP; sleep 4; adb shell input keyevent KEYCODE_WAKEUP; }
play "Nuit orange"; unlock; snap 20-accueil-musique; wake; snap 21-reveil-0s; snap 21-reveil-1s; sleep 1; snap 21-reveil-3s
unlock; snap 21-deverrouille; play "Marée basse"; unlock; wake; snap 22-reveil-0s; sleep 1; snap 22-reveil-2s; sleep 6; snap 22-reveil-9s
adb shell input keyevent KEYCODE_WAKEUP; sleep 1
adb shell am start -a android.media.action.MEDIA_PLAY_FROM_SEARCH -n app.sillon/.ui.MainActivity --es query Brume >/dev/null; sleep 5; wake; snap 22b-autre-album; adb shell input keyevent KEYCODE_SLEEP; sleep 6; adb shell input keyevent KEYCODE_MEDIA_NEXT; adb shell input keyevent KEYCODE_MEDIA_PREVIOUS; sleep 5; adb shell input keyevent KEYCODE_WAKEUP; snap 22c
adb shell input keyevent KEYCODE_SLEEP; sleep 25; echo "cpu ecran eteint:"; adb shell top -b -n 3 -d 5 | grep sillon | tail -2
adb shell input keyevent KEYCODE_WAKEUP; sleep 2; adb shell input keyevent KEYCODE_MEDIA_PAUSE; sleep 3; snap 23-pause; sleep 125; lockon; snap 24-pause-2min; adb shell dumpsys window | grep -iE 'isKeyguardShowing|mDreamingLockscreen' | head -2
echo "== photo fixe"; unlock; adb shell cmd wallpaper 2>/dev/null | head -3
adb shell am force-stop app.sillon; adb shell "sed -i 's#</map>#<string name=\"lockStill\">1</string></map>#' /data/data/app.sillon/shared_prefs/sillon.xml"
adb shell am start -n app.sillon/.ui.MainActivity >/dev/null; sleep 5; play "Nuit orange"; sleep 4; lockon; snap 30-fixe-a; unlock; play "Marée basse"; sleep 4; lockon; snap 31-fixe-b
unlock; adb shell am force-stop app.sillon; adb shell am start -n app.sillon/.ui.MainActivity >/dev/null; sleep 9; lockon; snap 32-fixe-relance
unlock; adb shell am start -n app.sillon/.ui.MainActivity > /dev/null; sleep 4; snap 40-app; for i in 1 2 3; do tap 'réglages|paramètres'; done; snap 41-reglages
for i in 1 2 3 4 5; do has; grep -q "écran verrouillé" u.xml && break; adb shell input swipe 600 2300 600 900 300; sleep 1; done; tap 'écran verrouillé'; sleep 1; snap 42-dialogue
adb logcat -d | grep -E "SillonLock|AndroidRuntime: (FATAL|Process|java)|FATAL|app.sillon.*(Exception|Error)" | head -40; adb logcat -d > shots/log.txt; gzip shots/log.txt; true

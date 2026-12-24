V=$1; mkdir -p shots data cache
if [ $V = tvos ]; then python3 - <<'P'
import os,subprocess
from concurrent.futures import ThreadPoolExecutor as E
def f(i):
    d='lib/Mes Clips/Artiste %02d - Clips'%i; os.makedirs(d,exist_ok=True)
    subprocess.run(['ffmpeg','-v','error','-y','-f','lavfi','-i','testsrc2=size=640x360:rate=25,hue=h=%d'%(i*60),'-f','lavfi','-i','sine=300','-t','9','-pix_fmt','yuv420p','-c:a','aac',d+'/01. Clip %d.mp4'%i],check=True)
list(E(4).map(f,range(6)))
os.makedirs('lib/Mes Clips/Artiste 00b - Clips'); open('lib/Mes Clips/Artiste 00b - Clips/01. Casse.mp4','w').write('x')
P
rm -rf "lib/Mes Clips/Nova Ray"; fi
SILLON_MUSIC_DIR=$PWD/lib SILLON_DATA_DIR=$PWD/data SILLON_CACHE_DIR=$PWD/cache SILLON_LISTEN=:4799 SILLON_ADMIN_USER=test SILLON_ADMIN_PASSWORD=testtest nohup ./srv > srv.log 2>&1 &
T=$(xcrun simctl create tv com.apple.CoreSimulator.SimDeviceType.Apple-TV-1080p) || exit 1
xcrun simctl bootstatus $T -b | tail -1
KEY=$(curl -s -u test:testtest localhost:4799/api/me | python3 -c 'import json,sys;print(json.load(sys.stdin)["apiKey"])')
xcrun simctl install $T dd/Build/Products/Release-appletvsimulator/Sillon.app
(while sleep 3; do P=$(pgrep -f "Sillon.app/Sillon" | head -1); [ -n "$P" ] && echo "$(date +%T) $(ps -o time=,rss= -p $P)"; done > cpu.log) &
xcodebuild test-without-building -project $V/Sillon.xcodeproj -scheme Trial -destination "id=$T" -derivedDataPath dd -resultBundlePath r.xcresult KEY=$KEY > test.log 2>&1; grep -E "MESURE|error:|passed|failed" test.log | head -30
cp cpu.log test.log shots/; xcrun xcresulttool export attachments --path r.xcresult --output-path shots/ui
true

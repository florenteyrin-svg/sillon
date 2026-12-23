V=$1; mkdir -p shots data cache lib
python3 - <<'P'
import os,subprocess
for i in range(8): subprocess.run(['ffmpeg','-v','error','-y','-f','lavfi','-i','testsrc2=size=1920x1080:rate=1,hue=h=%d,noise=alls=25'%(i*45),'-frames:v','1','-q:v','3','/tmp/t%d.jpg'%i],check=True)
k=0
for a in range(150):
    n=[1,1,2,4][a%4] if a<148 else 1
    d='lib/Mes Clips/Artiste %03d - Clips'%a; os.makedirs(d)
    for c in range(n):
        open('%s/%02d. Clip %d.mp4'%(d,c+1,c+1),'w').write('x'); os.link('/tmp/t%d.jpg'%(k%8),'%s/%02d. Clip %d.jpg'%(d,c+1,c+1)) if 0 else open('%s/%02d. Clip %d.jpg'%(d,c+1,c+1),'wb').write(open('/tmp/t%d.jpg'%(k%8),'rb').read()); k+=1
print(k,'clips',os.path.getsize('/tmp/t0.jpg')>>10,'Ko')
P
SILLON_MUSIC_DIR=$PWD/lib SILLON_DATA_DIR=$PWD/data SILLON_CACHE_DIR=$PWD/cache SILLON_LISTEN=:4799 SILLON_ADMIN_USER=test SILLON_ADMIN_PASSWORD=testtest nohup ./srv > srv.log 2>&1 &
nohup python3 proxy.py > proxy.log 2>&1 &
T=$(xcrun simctl create tv "com.apple.CoreSimulator.SimDeviceType.Apple-TV-4K-3rd-generation-4K") || T=$(xcrun simctl create tv com.apple.CoreSimulator.SimDeviceType.Apple-TV-1080p) || exit 1
xcrun simctl bootstatus $T -b | tail -1
KEY=$(curl -s -u test:testtest localhost:4799/api/me | python3 -c 'import json,sys;print(json.load(sys.stdin)["apiKey"])')
(while sleep 3; do P=$(pgrep -f "Sillon.app/Sillon" | head -1); [ -n "$P" ] && echo "$(date +%T) $(ps -o rss=,%cpu= -p $P)"; done > mem.log) &
(n=0; while sleep 8; do n=$((n+1)); xcrun simctl io $T screenshot --type=jpeg shots/$V-$n.jpg >/dev/null 2>&1; done) &
xcodebuild test-without-building -project $V/Sillon.xcodeproj -scheme Trial -destination "id=$T" -derivedDataPath dd KEY=$KEY > test.log 2>&1; grep -E "MESURE|error|passed|failed" test.log | head -30
cp mem.log proxy.log test.log shots/; echo "memoire max (Ko):"; sort -k2 -n mem.log | tail -1; tail -1 proxy.log

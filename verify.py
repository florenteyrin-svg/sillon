
import re,subprocess,json,os,urllib.request,numpy as np,glob
KEY=os.environ["KEY"]; U="http://localhost:4799"
def get(p): return json.load(urllib.request.urlopen(urllib.request.Request(U+p,headers={"Authorization":"Bearer "+KEY})))
def dec(p,rate): r=subprocess.run(["ffmpeg","-v","error","-i",p,"-f","s16le","-ac","2","-ar",str(rate),"pipe:1"],capture_output=True).stdout; return np.frombuffer(r,"<i2").reshape(-1,2).astype(np.int32)
log=open("shots/log.txt").read().splitlines()
songs={re.sub("^Rythme ","",os.path.basename(p).rsplit(".",1)[0]):p for p in glob.glob("lib/DJ/*/*")}
R=get("/rest/search3.view?query=Rythme&songCount=20&f=json&u=test&c=t&v=1.16.1&apiKey="+KEY) if 0 else None
print(songs)
ids={}
import base64
q=urllib.request.Request(U+"/rest/search3.view?query=Rythme&songCount=20&f=json&c=t&v=1.16.1&u=test&p=testtest"); s=json.load(urllib.request.urlopen(q))["subsonic-response"]["searchResult3"]["song"]
for x in s: ids[x["title"].removeprefix("Rythme ")]=x["id"]
name={v:k for k,v in ids.items()}
marks={}; 
for l in log:
    m=re.search(r"CONFIG pcm (\d+) rate (\d+) delay (\S+) pad (\S+) id (\S+) file (\d+) at (\S+) cut (\S+)",l)
    if m and m[7]!="null": marks.setdefault(int(m[6]),[]).append((int(m[7]),m[2],m[5]))
trans=[]
order=[re.search(r"CHANGE 1 .*\| (.*)",l)[1] for l in log if "CHANGE 1 " in l]
pairs=set()
for o in order:
    m=re.search(r"(\w+)[<>]* \*(\w+)<",o)
    if m: pairs.add((m[1],m[2]))
print("pairs",pairs)
full={}
for a,b in pairs:
    t=get(f"/api/mix/transition?from={ids[a]}&to={ids[b]}"); seg=urllib.request.urlopen(urllib.request.Request(f"{U}/api/mix/segment?id={ids[b]}&prev={ids[a]}&next=&rate={48000 if a=='quatre' else 44100}",headers={"Authorization":"Bearer "+KEY})).read(); open(f"seg-{a}-{b}.flac","wb").write(seg); full[a,b]=(t,dec(f"seg-{a}-{b}.flac",48000 if a=="quatre" else 44100))
for f in sorted(glob.glob("pcm/pcm-*")):
    k=int(f[-3:]); x=np.frombuffer(open(f,"rb").read(),"<i2")
    x=x[:len(x)//2*2].reshape(-1,2).astype(np.int32)
    for at,rate,_ in marks.get(k,[]):
        j=at//4; best=None
        for (a,b),(t,sg) in full.items():
            n=min(20000,len(x)-j)
            if n<4000 : continue
            d=np.abs(x[j:j+n]-sg[:n]).mean()
            if best is None or d<best[0]: best=(d,a,b,t)
        if not best: continue
        d,a,b,t=best
        # what was heard before: the song itself up to aOut
        rb=44100
        src=dec(songs[a],0 or (48000 if a=="quatre" else 44100)); r=48000 if a=="quatre" else 44100
        prev=None
        i=round(t["aOut"]*r); m=min(j,30000,i)
        cand=[(float(np.abs(x[j-m:j]-src[i+o-m:i+o]).mean()),o) for o in range(-1500,1501) if i+o-m>=0 and i+o<=len(src)]
        sg0=[(p,q) for (p,q) in full if q==a]
        e=min(cand) if cand else None
        print(f"file {k} join at {j}: {a}>{b} start of next differs by {d:.2f}; end of {a}: differs by {e[0]:.2f} with shift {e[1]} samples (over {m})")

import sys,time,os
for p in (5,30,60): print(f"@{p}",file=sys.stderr,flush=True); time.sleep(1.5)
os.execvp("python3",["python3",os.path.join(os.path.dirname(os.path.abspath(__file__)),"dj/sillon_dj.py")]+sys.argv[1:])

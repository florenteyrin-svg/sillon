import re,sys
prev=None; rows=[]
for l in open(sys.argv[1]):
    m=re.search(r" p (\d+) (\d+) (-?\d+) ([01])",l)
    if m: rows.append(tuple(map(int,m.groups())))
    m=re.search(r"CHANGE 1 .*?\| (.*)",l)
    if m: rows.append(("C",m[1].strip()))
for i,r in enumerate(rows):
    if r[0]=="C":
        a=[x for x in rows[max(0,i-9):i] if x[0]!="C"]; b=[x for x in rows[i+1:i+25] if x[0]!="C"]
        lo=sorted(t-p for t,p,_,_ in a)[len(a)//2]; hb=sorted(t-p for t,p,_,_ in b[8:])[len(b[8:])//2]
        print(r[1], "| end of file at pos", hb-lo, "(compare with the cut)")

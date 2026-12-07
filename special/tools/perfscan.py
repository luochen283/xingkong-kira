import re,sys,glob
sys.path.insert(0,'/home/user/workspace/tools')
from ktstrip import strip_keep_lines as strip
SAFE=re.compile(r'\b(LaunchedEffect|produceState|rememberCoroutineScope|remember|withContext|runCatching)\b|\.launch\s*[({]|\blaunch\s*\{')
CAP=re.compile(r'\.(database|storage|kv|mediaStore)\s*\.')
EFFECT=re.compile(r'\b(LaunchedEffect|DisposableEffect)\s*\(([^)]*)\)')
SP=re.compile(r'(\w+)\s*:\s*PluginScreenContext\b'); RS=re.compile(r'registerScreen\s*\([^)]*\)\s*\{\s*(\w+)\s*->')
COMPO=re.compile(r'^\s*@Composable\b'); FUN=re.compile(r'^\s*(?:(?:private|internal|public|inline|suspend)\s+)*fun\s+')
LOOP=re.compile(r'^\s*(?:for|while)\s*\(|\.(forEach|map|filter|onEach)\s*\{')
INTX=re.compile(r'\binTransaction\s*[({]'); ITEMS=re.compile(r'\bitems\s*\(')
LAZY=re.compile(r'\b(LazyColumn|LazyRow|LazyVerticalGrid|LazyHorizontalGrid)\s*[({]')
OBS=re.compile(r'observeEntries\s*\(\s*\)\s*\.?\s*collectAsState'); IGN='kira-perf-ignore:'
def blocks(lines,op):
    r=[]
    for i,l in enumerate(lines):
        if not op.search(l) or '{' not in l: continue
        d=0;k=i
        while k<len(lines):
            d+=lines[k].count('{')-lines[k].count('}')
            if d<=0: break
            k+=1
        r.append(range(i,min(k,len(lines)-1)+1))
    return r
def compbodies(lines):
    r=[];i=0
    while i<len(lines):
        if COMPO.search(lines[i]):
            j=i+1
            while j<len(lines) and not FUN.search(lines[j]): j+=1
            if j>=len(lines): break
            d=0;st=False;k=j
            while k<len(lines):
                d+=lines[k].count('{')-lines[k].count('}')
                if '{' in lines[k]: st=True
                if st and d<=0: break
                k+=1
            r.append(range(j,min(k,len(lines)-1)+1)); i=k+1
        else: i+=1
    return r
def reason(raw,i):
    for c in (i,i-1):
        if 0<=c<len(raw):
            p=raw[c].find(IGN)
            if p>=0 and raw[c][p+len(IGN):].strip(): return raw[c][p+len(IGN):].strip()
    return None
def scan(f):
    raw=open(f).read(); rl=raw.split('\n'); lines=strip(raw).split('\n')
    names=set(x.group(1) for x in SP.finditer(raw))|set(x.group(1) for x in RS.finditer(raw))
    cb=compbodies(lines); sb=blocks(lines,SAFE); loop=-1; E=[];W=[];I=[]
    for i,l in enumerate(lines):
        def rep(lv,r,d):
            why=reason(rl,i); (I if why else lv).append((i+1,r,d,why))
        mm=EFFECT.search(l)
        if mm:
            bad=next((k for k in (x.strip() for x in mm.group(2).split(',')) if k in names),None)
            if bad: rep(E,'P1',f"{mm.group(1)} key={bad}")
        if any(i in r for r in cb) and CAP.search(l) and not (any(i in r for r in sb) or SAFE.search(l)):
            rep(E,'P2',f"context.{CAP.search(l).group(1)}")
        if LOOP.search(l): loop=i
        if INTX.search(l) and 1<=i-loop<=6: rep(W,'P3','循环内 inTransaction')
        if ITEMS.search(l) and 'key' not in l and any(LAZY.search(lines[t]) for t in range(max(0,i-8),i)):
            rep(W,'P4','items 无 key')
        if OBS.search(l): rep(W,'P5','observeEntries+collectAsState')
    return E,W,I
if __name__=='__main__':
    tot=[0,0,0]
    for f in sys.argv[1:]:
        E,W,I=scan(f)
        if E or W or I: print(f"{f}")
        for ln,r,d,_ in E: print(f"  ERROR  :{ln} [{r}] {d}")
        for ln,r,d,_ in W: print(f"  WARN   :{ln} [{r}] {d}")
        for ln,r,d,w in I: print(f"  IGNORE :{ln} [{r}] {d} ← {w}")
        tot[0]+=len(E);tot[1]+=len(W);tot[2]+=len(I)
    print(f"\n总计：{tot[0]} error / {tot[1]} warn / {tot[2]} 豁免")

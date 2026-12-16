import sys, os, json, re
from pathlib import Path
sys.path.insert(0,str(Path(__file__).absolute().parent))
from inspect_layout_once import *
from cold_build import inputs
b=H/'.dsh-build'
print('build records',sorted(x.name for x in b.iterdir())[:15])
f=b/'client-build-environment.json'
if f.is_file() and f.resolve()==f:
    v=json.loads(f.read_bytes()).get('environment',{}).get('DSH_CLIENT_COMMIT_HASH','')
    print('public commit prefix',v if re.fullmatch('[a-f0-9]{7,40}',v) else 'none')
for n in OLD+['.build-npm','.npm-cache','node-compile-cache']:
    p=R/n; stats=collections.Counter(); links=[]
    for f,t in walk(p):
        if t=='link': links.append((str(f.relative_to(p))[:80],os.path.isabs(os.readlink(f))))
        else:stats['/'.join(f.relative_to(p).parts[:2])]+=1
    print(n,stats.most_common(14),len(links),links[:3])
print('deployment recovery',sorted(x.name for x in (D/'recovery').iterdir()))
counts=collections.Counter()
for d,sub,files in os.walk(H,followlinks=False):
    p=Path(d)
    sub[:]=[s for s in sub if s not in ('node_modules','lib','dist','.dsh-build','target')]
    for x in sub+files:
        f=p/x
        if f.is_symlink():counts['link']+=1
        if re.search(r'(^\.env|^\.git$|^\.npmrc$|^\.pnpmfile|^\.pnpmrc$)',x):counts['excluded']+=1
print('hub source check',counts)
print('PNPM store links',sum(t=='link' for f,t in walk(D/'pnpm-store')))
print('old modules metadata',[(str(f.relative_to(H)),f.lstat().st_size) for f in (H/'node_modules').iterdir() if f.name.startswith('.') and not f.is_symlink() and f.is_file()])

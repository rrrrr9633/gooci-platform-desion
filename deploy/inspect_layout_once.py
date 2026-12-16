from pathlib import Path
import os, stat, re, subprocess, collections, sys
R=Path('/Users/chenhaoran/Desktop/demo/pgsql')
D=R/'deploy'
assert R.resolve()==R and D.resolve()==D and Path.cwd()==R
H=R/'ai-hub'
assert H.resolve()==H
OLD=['verify-standalone-fpqqgjq0','verify-standalone-_nxdhcrc','verify-standalone-uplf5qes','standalone-build-1gyuv0cw','standalone-build-8no_d_z8']

def occupied():
    p=subprocess.run(['lsof','-nP','-Fn'],capture_output=True)
    if p.stderr or p.returncode: raise RuntimeError('lsof incomplete')
    names=[x[1:] for x in os.fsdecode(p.stdout).splitlines() if x.startswith('n'+str(R)+'/')]
    ids=subprocess.check_output(['docker','ps','-q'],text=True).split()
    if ids:
        mounts=subprocess.check_output(['docker','inspect','--format','{{range .Mounts}}{{println .Source}}{{end}}',*ids],text=True).splitlines()
        for x in mounts:
            if not x:continue
            if x.startswith('/host_mnt/'): x=x[9:]
            if x.startswith(str(R)+'/'): names.append(x)
            elif x==str(R) or str(R).startswith(x.rstrip('/')+'/'):raise RuntimeError('ancestor mount')
    print('busy',collections.Counter(x[len(str(R))+1:].split('/')[0] for x in names))
    return set(names)

def walk(p):
    assert not p.is_symlink() and p.stat().st_dev==R.stat().st_dev and not os.path.ismount(p)
    for child in p.iterdir():
        if child.is_symlink(): yield child,'link'
        elif child.is_dir():yield from walk(child)
        elif child.is_file(): yield child,'file'
        else:raise RuntimeError('special')

def modules(p):
    for child in p.iterdir():
        if child.is_symlink() or not child.is_dir():continue
        if child.name=='node_modules':yield child
        elif child.name not in ('.git','dist','lib','.dsh-build','.cache','node-compile-cache','target','.pnpm-store'):yield from modules(child)

if __name__=='__main__':
    print('root',sorted(q.name for q in R.iterdir()))
    print('deploy',sorted(q.name for q in D.iterdir()))
    print('hub',sorted(q.name for q in H.iterdir()))
    print('node_modules',len(list(modules(H))))
    occupied()
    for p in R.glob('*.py'):
        assert not p.is_symlink()
        print(p.name,[s.strip()[:120] for s in p.read_text().splitlines() if re.search(r'ROOT\s*/\s*.[fb]|ROOT.parent|__file__|/pgsql|\.py[\x27\"]|^H\s*=|^F\s*=|^B\s*=|^SQL\s*=',s) and not re.search(r'(?i)password|secret|token|jdbc|key\s*=',s)])
    for n in OLD:
        p=R/n; stats=collections.Counter();size=0
        for f,t in walk(p):
            rel=str(f.relative_to(p)); size+=f.lstat().st_size
            stats[re.sub(r'/files/[\da-f]{2}/[\da-f]{126}(-exec)?$', '/files/HASH',rel) if t=='file' else 'link']+=1
        print(n,len(stats),size,stats.most_common(8))

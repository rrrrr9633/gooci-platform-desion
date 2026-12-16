"""One-time relocation of the standalone importer family; never import the old scripts."""
from pathlib import Path
import ast, os, re, subprocess, stat, sys

D = Path(__file__).absolute().parent
R = D.parent
H = R/'ai-hub'
M = D/'migration'
S = D/'ai-hub-store'
NAMES = '''align_hub_markdown build_hub_web build_standalone complete_standalone complete_web_inputs finish_hub import_standalone migrate_hub_types pg17_probe restore_hub_projects verify_hub_projects verify_standalone verify_web_build'''.split()


def check(ok, message):
    if not ok:
        raise RuntimeError(message)


def occupied():
    check(D.resolve()==D and R==Path('/Users/chenhaoran/Desktop/demo/pgsql'), 'location')
    ps = subprocess.check_output(['docker','ps','-aq'], text=True).split()
    mounts = set()
    if ps:
        fmt = '{{range .Mounts}}{{println .Source}}{{end}}'
        mounts = {Path(p.removeprefix('/host_mnt')) for p in subprocess.check_output(['docker','inspect','--format',fmt,*ps],text=True).splitlines() if p.startswith('/')}
    files = subprocess.run(['lsof','-nP','-Fn'], capture_output=True, text=True, errors='replace')
    check(files.returncode==0 and 'WARNING:' not in files.stderr,'incomplete open files')
    opened = {Path(line[1:]) for line in files.stdout.splitlines() if line.startswith('n'+str(R)+'/')}
    return lambda p: any(x==p or p in x.parents for x in opened|mounts) or any(x in p.parents for x in mounts)


def relocate():
    busy = occupied()
    check(not M.is_symlink() and not M.exists() and not busy(M),'destination exists or busy')
    originals, updated, identities = {}, {}, {}
    for name in NAMES:
        p=R/(name+'.py')
        info=p.lstat()
        check(not busy(p) and stat.S_ISREG(info.st_mode) and info.st_nlink==1,'linked/busy '+p.name)
        identities[p]=info
        originals[p]=raw=p.read_bytes()
        text=raw.decode('utf8')
        if name=='import_standalone':
            head="ROOT = Path('/Users/chenhaoran/Desktop/demo/pgsql')"
            refs="PROJECTS = {'yanwei-platform': ROOT.parent/'yanwei-platform', 'ai-hub': ROOT.parents[1]/'gooci-harness'}"
            check(head in text and refs in text, 'unexpected roots')
            text=text.replace(head,"ROOT = Path(__file__).absolute().parents[2]").replace(refs,"# Migration inputs are separate from live applications. No external checkout is used.\nPROJECTS = {name: ROOT/'deploy'/'migration-inputs'/name for name in ('yanwei-platform','ai-hub')}")
        text=text.replace('Path(__file__).resolve().parent!=ROOT',"Path(__file__).resolve().parent!=ROOT/'deploy'/'migration'")
        check('Path(__file__).resolve().parent!=ROOT:' not in text and '/Users/chenhaoran/Desktop/' not in text, 'unresolved root '+p.name)
        compile(text,str(M/p.name),'exec')
        updated[p]=text.encode()
    check(len(updated)==13 and not (D/'migration-inputs').is_symlink(), 'inventory')
    M.mkdir(mode=0o700)
    for p,content in updated.items():
        q=M/p.name
        with q.open('xb') as f:
            f.write(content)
        q.chmod(identities[p].st_mode & 0o755)
        check(q.read_bytes()==content,'destination verification')
    busy = occupied()
    for p,info in identities.items():
        check(not busy(p) and p.lstat()==info and not p.is_symlink() and p.read_bytes()==originals[p], 'changed source')
    for p in originals:
        p.unlink()
    print('deployed migration scripts',len(updated),'source bytes',sum(map(len,originals.values())), 'destination bytes',sum(map(len,updated.values())), 'changed',[p.name for p in updated if originals[p]!=updated[p]])


def inventory(p):
    check(not p.is_symlink() and p.is_dir() and p.resolve()==p,'unsafe directory')
    count = size = links = 0
    def fail(e): raise e
    for d,dirs,files,fd in os.fwalk(p, follow_symlinks=False, onerror=fail):
        for n in dirs+files:
            s=os.stat(n,dir_fd=fd,follow_symlinks=False)
            check(n not in {'.git','.svn','.hg'} and s.st_dev==p.stat().st_dev,'repository or mount')
            if stat.S_ISREG(s.st_mode):
                count+=1; size+=s.st_size
            elif stat.S_ISLNK(s.st_mode): links+=1
            else: check(stat.S_ISDIR(s.st_mode),'special file')
    return count,size,links


def preview():
    busy=occupied()
    for p in [H,S,R/'.build-npm',R/'.npm-cache',R/'node-compile-cache',R/'verify-standalone-fpqqgjq0',R/'verify-standalone-_nxdhcrc',R/'verify-standalone-uplf5qes',R/'standalone-build-1gyuv0cw',R/'standalone-build-8no_d_z8']:
        if busy(p) or p.is_symlink(): print('protected',p.name);continue
        if not p.is_dir(): continue
        if p==H:
            extra=set()
            for root,ds,fs in os.walk(H):
                base=Path(root)
                for name in ds[:]:
                    if name in {'node_modules','lib','dist','.dsh-build','build','bin','.git'}:
                        if name not in ('node_modules','lib') or 'package.json' not in fs: extra.add(str((base/name).relative_to(H)))
                        ds.remove(name)
                for n in fs:
                    if n.startswith('.env') or n in {'.npmrc','.pnpmfile.cjs'}: extra.add('sensitive config present at '+str(base.relative_to(H)))
            print('hub output candidates',sorted(extra)[:35]); continue
        print(p.name, sorted(x.name for x in p.iterdir())[:12])
        if 'standalone-' in p.name:
            for root,ds,fs in os.walk(p):
                if len(Path(root).relative_to(p).parts)>4 or len(ds)>20: ds.clear();continue
                print('structure',Path(root).relative_to(p),ds[:6],fs[:4])
    print('root',sorted(p.name for p in R.iterdir()))


if __name__=='__main__':
    os.umask(0o077)
    try: relocate()
    finally: preview()

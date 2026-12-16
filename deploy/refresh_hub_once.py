"""Finish the verified pnpm switch without reinstalling or moving live workspaces."""
from pathlib import Path
import json, os, re, runpy, shutil, stat

D = Path(__file__).absolute().parent
if D.resolve() != D or (D/'relocate_once.py').is_symlink():
    raise RuntimeError('linked deploy')
ops = runpy.run_path(str(D/'relocate_once.py'))
R,H,S,check,occupied = (ops[k] for k in ('R','H','S','check','occupied'))
old = 'verify-standalone-fpqqgjq0'
backs = ['hub-rollback-gm_yr0km','hub-rollback-b9cs_9xf']


def fail(e): raise e


def verify():
    check(H.resolve()==H and S.resolve()==S and (S/'v11').resolve()==S/'v11' and (S/'v11').is_dir(), 'stable paths')
    meta = H/'node_modules/.modules.yaml'
    record = H/'.dsh-build/client-build-environment.json'
    page = H/'apps/web/dist/index.html'
    for f in [meta,record,page]:
        check(f.resolve()==f and f.is_file() and f.stat().st_size>0, 'formal output missing or linked')
    check(json.loads(meta.read_bytes())['storeDir']==str(S/'v11'), 'store changed')
    check(json.loads(record.read_bytes())['environment']['DSH_CLIENT_COMMIT_HASH']=='b6105a4', 'build record changed')
    for root in (H,R/'gooci',R/'yanwei-platform',D/'migration'):
        check(root.resolve()==root, 'linked project')
        for d,dirs,files in os.walk(root,followlinks=False,onerror=fail):
            for n in dirs+files:
                p=Path(d)/n
                if p.is_symlink(): ref=os.readlink(p)
                elif n=='.modules.yaml' or ('node_modules' not in p.parts and n in ('pnpm-workspace.yaml','pnpm-lock.yaml','package.json','package-lock.json')):
                    check(stat.S_ISREG(p.lstat().st_mode),'nonregular manifest')
                    ref=p.read_text()
                else: continue
                check(not any(x in ref for x in [old,*backs]),'remaining reference')
    print('verified formal pnpm store v11, web output, upstream b6105a4, no old dependency references')


def signature(info):
    return (info.st_dev,info.st_ino,info.st_mode,info.st_nlink,info.st_size,info.st_mtime_ns,info.st_ctime_ns)


def allowed(rel,info,base):
    link=stat.S_ISLNK(info.st_mode)
    if base.name==old:
        if link: return bool(re.fullmatch(r'pnpm/store/v11/projects/[0-9a-f]{32}(/project)?',rel))
        return bool(re.fullmatch(r'(pnpm/store/v11/(index\.db|files/[0-9a-f]{2}/[0-9a-f]{126}(-exec)?)|cache/pnpm/(lockfile-verified\.jsonl|v11/metadata(-full)?/registry\.npmjs\.org/[^/]+(/[^/]+)?\.json)|tsx-501/[0-9]+-[0-9a-f]+)',rel))
    if base.name==backs[1]:
        if not rel.startswith('failed/'): return False
        rel=rel[7:]
    parts=Path(rel).parts
    if 'node_modules' in parts:
        live=H.joinpath(*parts[:parts.index('node_modules')+1])
        return live.resolve()==live and live.is_dir()
    if link: return False
    if not (rel.startswith(('.dsh-build/','apps/web/dist/','native/system/packages/darwin-arm64/bin/')) or 'lib' in parts or rel.endswith('.tsbuildinfo')): return False
    if re.search(r'(^|/)(\.env|\.npmrc|secrets?\.|id_rsa)|\.(key|pem|p12|jks)$',rel,re.I): return False
    live=H/rel
    return live.resolve()==live and live.is_file()


def audit(base):
    first=base.lstat()
    check(stat.S_ISDIR(first.st_mode) and base.resolve()==base, 'linked candidate')
    states={}; count=size=links=0
    for d,dirs,files,fd in os.fwalk(base,follow_symlinks=False,onerror=fail):
        for n in dirs+files:
            info=os.stat(n,dir_fd=fd,follow_symlinks=False)
            check(info.st_dev==first.st_dev and n not in ('.git','.svn','.hg'),'mount or repository')
            rel=str((Path(d)/n).relative_to(base))
            states[rel]=signature(info)
            if stat.S_ISDIR(info.st_mode): continue
            check(stat.S_ISREG(info.st_mode) or stat.S_ISLNK(info.st_mode),'special file')
            check(allowed(rel,info,base),'unconfirmed output or cache entry')
            if stat.S_ISLNK(info.st_mode): links+=1
            else: count+=1;size+=info.st_size
    check(signature(first)==signature(base.lstat()),'candidate changed during inventory')
    return signature(first),states,(count,size,links)


def remove(base):
    if not os.path.lexists(base): print('absent',base.name);return
    check(not occupied()(base),'active path')
    before=audit(base)
    check(before==audit(base),'entry change')
    check(not occupied()(base),'new open handle or mount')
    fd=os.open(base.parent,os.O_DIRECTORY|os.O_NOFOLLOW)
    try:
        check(signature(os.stat(base.name,dir_fd=fd,follow_symlinks=False))==before[0],'candidate changed')
        shutil.rmtree(base.name,dir_fd=fd)
    finally: os.close(fd)
    check(not os.path.lexists(base),'remaining path')
    print('removed',base.name,'files bytes links',before[2],flush=True)


if __name__=='__main__':
    check(shutil.rmtree.avoids_symlink_attacks,'unsafe removal')
    verify()
    for p in (D/backs[1],D/backs[0],R/old):
        try: remove(p)
        except (OSError,RuntimeError) as e: print('retained',p.name,str(e) if isinstance(e,RuntimeError) else type(e).__name__)
    print('root',sorted(p.name for p in R.iterdir()))

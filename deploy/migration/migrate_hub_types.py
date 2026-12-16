"""Migrate the two reviewed upstream type declarations, check production imports and build the copy."""
from pathlib import Path
import re, os, subprocess as sp, sys, json
from verify_standalone import ROOT, PROJECTS, H, PRIVATE, env

src = PROJECTS['ai-hub']
if src.resolve()!=src or H.resolve()!=H or H.parent!=ROOT: raise ValueError('project path')

def checked(p):
    if p.resolve()!=p or not p.is_file() or p.stat().st_nlink!=1: raise ValueError(p.name)
    with os.fdopen(os.open(p,os.O_RDONLY|os.O_NOFOLLOW),'rb') as f: return f.read()

def modules():
    missing=set(); added=set(); variables=set(); profiles=[]; flags=set()
    for top in ('apps/cli','packages','vendor','native/system'):
        for base,dirs,files in os.walk(H/top):
            d=Path(base); rel=d.relative_to(H)
            dirs[:]=[v for v in dirs if not v.startswith('.') and v not in ('node_modules','dist','test','tests','coverage','target') and (v!='lib' or 'src' in rel.parts) and not (d/v).is_symlink()]
            for f in files:
                if f=='package.json':
                    obj=json.loads(checked(d/f)); profile=obj.get('dsh',{}).get('profile')
                    if profile:profiles.append(str(rel))
                if not (f.endswith(('.ts','.tsx','.mjs','.yml')) and ('src' in rel.parts or f=='cordis.patch.yml')):continue
                text=checked(d/f).decode()
                variables.update(re.findall(r'\bGOOCI_[A-Z0-9_]+',text))
                if 'web-startup' in str(rel) or 'web-app' in str(rel):flags.update(re.findall(r'--(?:port|host|no-open|no-browser)\b',text))
                for item in re.findall(r'''(?:from\s+|import(?:\s+|\s*\())['"](\.{1,2}/[\w/.-]+)['"]''',text):
                    p=Path(os.path.abspath(d/item))
                    if H not in p.parents or p.resolve()!=p or p.exists():continue
                    r=p.relative_to(H); old=src/r
                    if p.suffix not in ('.tsx','.ts','.mjs','.css','.js','.vue') or 'src' not in r.parts: continue
                    if not old.is_file() or old.is_symlink():missing.add(str(r));continue
                    if set(r.parts)&{'fixtures','test','tests','data','cache','sessions','private','node_modules'} or '.spec.' in item:continue
                    body=checked(old)
                    if PRIVATE.search(body.decode()):missing.add(str(r));continue
                    p.parent.mkdir(parents=True,exist_ok=True)
                    with p.open('xb') as out:out.write(body)
                    added.add(str(r))
    print('Added runtime files:',sorted(added)[:20],'unresolved source candidates:',sorted(missing)[:15]);print('Profiles',profiles[:8],'web controls',sorted(flags));print('GOOCI identifiers only:',sorted(variables)[:65])

def fix():
    changes=[('packages/api/terminal-controller/src/index.ts',
      'return () => { if (this.employeeLaunch === resolve) this.employeeLaunch = undefined }',
      'return () => { if (this.employeeLaunch === resolve) delete this.employeeLaunch }'),
     ('packages/client/connection/src/rpc-host.ts',
      "'connection/rpc-scope'(headers: Headers, next: () => Promise<ConnectionRpcResult>): Promise<ConnectionRpcResult>",
      "'connection/rpc-scope'(headers: Headers, next: () => Promise<ConnectionRpcResult<unknown>>): Promise<ConnectionRpcResult<unknown>>")]
    for name,old,new in changes:
        original=checked(src/name); dest=H/name; before=checked(dest)
        if original.count(old.encode())!=1:raise ValueError('baseline changed: '+name)
        expected=original.replace(old.encode(),new.encode())
        if before==expected:continue
        if original!=before:raise FileExistsError('preserving user changes: '+name)
        with os.fdopen(os.open(dest,os.O_RDWR|os.O_NOFOLLOW),'r+b') as out:
            if out.read()!=before or os.fstat(out.fileno()).st_nlink!=1:raise ValueError('changed')
            out.seek(0);out.write(expected);out.truncate()
        if checked(dest)!=expected:raise ValueError('failed migration')
        print('fixed',name)

def build():
    rev=sp.run(['git','--no-optional-locks','rev-parse','--verify','HEAD'],cwd=src,env={**env,'GIT_CONFIG_NOSYSTEM':'1','GIT_CEILING_DIRECTORIES':str(src.parent)},capture_output=True,text=True,check=True).stdout.strip()
    if not re.fullmatch(r'[a-f0-9]{40}',rev):raise ValueError('revision')
    result=sp.run(['pnpm','run','build'],cwd=H,env={**env,'DSH_CLIENT_COMMIT_HASH':rev},capture_output=True,text=True,timeout=540)
    lines=(result.stdout+'\n'+result.stderr).splitlines()
    print('pnpm run build exit',result.returncode,'type errors',sum('error TS' in line for line in lines))
    for s in dict.fromkeys([l for l in lines if re.search('cannot|not found|ENOENT|TS[0-9]{4}|failed|error|missing|resolve|typecheck',l,re.I)][:20]+lines[-5:]):
        if not PRIVATE.search(s) and not re.search('password|token|secret',s,re.I):print(s[:220])
    print('CLI entry exists:',(H/'apps/cli/lib/bin.js').is_file())
    return result.returncode

if __name__=='__main__':
    modules();fix();sys.exit(build())

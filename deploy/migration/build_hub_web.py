"""Verify and restore the locked Web workspace needed by the standalone CLI build."""
import json, re, sys, subprocess as sp
from pathlib import Path
from verify_web_build import preflight, install
from verify_hub_projects import H, src, original, PRIVATE, env, verify


def manifest():
    rel=Path('apps/web/package.json')
    path=H/rel
    if path.resolve()!=path or path.is_symlink():raise ValueError('web path')
    text=original(rel)
    data=json.loads(text)
    name=data.get('name','')
    if not re.fullmatch(r'(?:@[\w.-]+/)?[\w.-]+',name) or 'web' not in name.lower():raise ValueError('Web identity')
    print('web workspace',name, 'manifest fields',list(data),'script names',list(data.get('scripts',{})))
    root=json.loads((H/'package.json').read_text())
    print('build:web',root['scripts']['build:web'][:120] if not PRIVATE.search(root['scripts']['build:web']) else 'review')
    lock=H/'pnpm-lock.yaml'
    if lock.resolve()!=lock or not re.search(r'(?m)^  apps/web:\s*$',lock.read_text()):raise ValueError('no lock entry')
    groups={'dependencies','devDependencies','peerDependencies','optionalDependencies'}
    for group in groups:
        for key,val in data.get(group,{}).items():
            if not re.fullmatch(r'(?:@[\w.-]+/)?[\w.-]+',key) or not re.fullmatch(r'(?:(?:workspace|catalog):)?[~*^<>=\d\w.+| -]*',val):raise ValueError('review dependency')
    if not any('vite' in data.get(k,{}) for k in groups):raise ValueError('no vite dependency')
    allowed=groups|{'name','version','description','private','type','license','scripts','engines','sideEffects','packageManager','files','exports','imports','publishConfig','keywords','author','homepage','repository','bugs','main','module','types','browser','style','contributors','funding','peerDependenciesMeta'}
    if set(data)-allowed:raise ValueError('unexpected workspace metadata')
    if re.search(r'(?i)(?:_auth|api[_-]?key|password|secret|credential\s*[:=]|bearer\s|/Users/|file:|\$\{|\.env\b|://[^/\s]+@|-----BEGIN)',text) or PRIVATE.search(text):raise ValueError('unsafe workspace metadata')
    for key,cmd in data.get('scripts',{}).items():
        if key in {'preinstall','postinstall','install','prepare','prebuild','postbuild'} or re.search(r'(?i)(?:curl|wget|https?:|\$\(|`|(?:^|\s)\.\./\.\./\.\./)',cmd):raise ValueError('review lifecycle')
    if path.exists() and path.read_text()!=text:raise ValueError('preserve existing web package')
    if not path.exists():
        with path.open('x') as f:f.write(text)
    print('web manifest verified against source')


def port():
    base=H/'packages/bundle/web-app/src'
    for path in base.glob('gooci*.ts'):
        if path.resolve()!=path or path.name.endswith('.d.ts'):continue
        text=path.read_text()
        if '8888' in text or '8080' in text or path.name=='gooci-dot-env.ts':
            print(path.name,'origin limits',[(n,line.strip()[:170]) for n,line in enumerate(text.splitlines(),1) if ('8888' in line or '8080' in line or 'readFileSync' in line or 'GOOCI_EMPLOYEE_IMAGE_ID' in line) and not PRIVATE.search(line) and not re.search('credential|secret|password',line,re.I)][:10])
    rel=Path('packages/bundle/web-app/src/gooci-employee-origin.ts');p=H/rel
    if p.resolve()!=p or p.stat().st_nlink!=1:raise ValueError('origin path')
    old=original(rel)
    match="origin.protocol === 'http:' && origin.port === '8888' && loopbackHost(origin.hostname)"
    if old.count(match)!=1:raise ValueError('review origin policy')
    new=old.replace(match,"origin.protocol === 'http:' && (origin.port === '8888' || origin.port === '20009') && loopbackHost(origin.hostname)")
    if p.read_text() not in (old,new):raise ValueError('preserve local edits')
    if p.read_text()==old:p.write_text(new)
    check="""import { goociEmployeeOrigin,goociLocalEmployeeOrigin,goociAccessUrl } from './packages/bundle/web-app/src/gooci-employee-origin.ts';
import assert from 'node:assert/strict';
const url='http://127.0.0.1:20009';
assert.equal(goociLocalEmployeeOrigin({GOOCI_DELIVERY_EDITION:'local', GOOCI_LOCAL_HARNESS_ORIGIN:url}),url);
assert.equal(goociAccessUrl(url,'http://127.0.0.1:20006'),'http://127.0.0.1:20006/api/cloud-launch/access');
for(const input of ['http://127.0.0.1:20004','http://127.0.0.1:20008','http://example.invalid:20009',url+'/foo']) assert.throws(()=>goociEmployeeOrigin(input));
console.log('origin unit checks: explicit independent port accepted; other ports, nonlocal HTTP and paths rejected; no requests');"""
    test=sp.run(['node','--import','tsx/esm','--input-type=module','-e',check],cwd=H,env=env,capture_output=True,text=True)
    print('origin check',test.returncode,test.stdout[:200])
    if test.returncode:print('origin check failure',re.findall(r'\b(?:ERR_[A-Z_]+|\w*Error)\b',test.stderr)[:6])
    return test.returncode

if __name__=='__main__':
    preflight()
    status=port()
    manifest()
    if 'install' in sys.argv:install()
    try:result=verify()
    finally:preflight()
    sys.exit(result or status)

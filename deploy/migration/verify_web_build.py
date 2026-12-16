"""Restore the Web workspace manifest, install locked dependencies, build, and report only deployment diagnostics."""
import os, sys, re, json, subprocess as sp, hashlib
from verify_hub_projects import H,src,original,PRIVATE,env,verify
from pathlib import Path


def web_manifest():
    rel=Path('apps/web/package.json'); out=H/rel
    if out.resolve()!=out or out.is_symlink():raise ValueError('web path')
    text=original(rel); meta=json.loads(text)
    if not meta.get('private') or not re.fullmatch(r'@deepseek-ai/[a-z0-9_-]+',meta.get('name','')):raise ValueError('review workspace identity')
    allowed={'name','version','description','private','type','license','scripts','dependencies','devDependencies','peerDependencies','optionalDependencies','engines','sideEffects','packageManager','files','exports','imports','publishConfig','keywords','author','homepage','repository','bugs'}
    if set(meta)-allowed:
        print('review fields',sorted(set(meta)-allowed));raise ValueError('web metadata')
    for group in ('dependencies','devDependencies','peerDependencies','optionalDependencies'):
        for key,val in meta.get(group,{}).items():
            if not re.fullmatch(r'(?:@[\w.-]+/)?[\w.-]+',key) or not re.fullmatch(r'(?:(?:workspace|catalog):)?[~*^<>=\d\w.+| -]*',val):raise ValueError('review dependency')
    if not any('vite' in meta.get(k,{}) for k in ('dependencies','devDependencies')):raise ValueError('no vite dependency')
    if re.search(r'(?i)(?:_auth|api[_-]?key|password|secret|credential|bearer\s|/Users/|file:|\$\{|\.env\b|://[^/\s]+@)',text) or PRIVATE.search(text):raise ValueError('review web metadata policy')
    for key,cmd in meta.get('scripts',{}).items():
        if key in {'preinstall','postinstall','install','prepare','prebuild','postbuild'} or re.search(r'(?i)(?:curl|wget|https?:|\$\(|`|(?:^|\s)\.\./\.\./\.\./)',cmd):raise ValueError('review lifecycle')
    if not out.exists():
        with out.open('x') as f:f.write(text)
    if out.read_text()!=text:raise ValueError('preserve existing manifest')
    print('verified original web package manifest; scripts:',sorted(meta.get('scripts',{})))


def install():
    cmd=['pnpm','install','--frozen-lockfile','--ignore-scripts','--prefer-offline','--reporter=append-only']
    result=sp.run(cmd,cwd=H,env=env,timeout=600,text=True,stdout=sp.PIPE,stderr=sp.STDOUT)
    print('frozen install exit',result.returncode)
    if result.returncode:
        for s in result.stdout.splitlines()[-16:]:
            if not PRIVATE.search(s) and not re.search('https?://|password|token|credential|secret',s,re.I):print(s[:180])
        raise SystemExit(result.returncode)


def preflight():
    result=sp.run(['lsof','-nP','-a','-iTCP:20000-20009','-sTCP:LISTEN'],capture_output=True,text=True)
    if result.returncode:raise ValueError('port inventory unavailable')
    print('listeners',sorted(set(re.findall(r':(2000\d) ',result.stdout))))
    names='GOOCI_DELIVERY_EDITION GOOCI_LOCAL_HARNESS_ORIGIN GOOCI_LOCAL_WORKBENCH_ORIGIN GOOCI_LOCAL_DEPLOYMENT_ID GOOCI_LOCAL_DEPLOYMENT_CREDENTIAL GOOCI_EMPLOYEE_IMAGE_ID GOOCI_YANWEI_API_URL PGSQL_YANWEI_HOST PGSQL_YANWEI_PORT PGSQL_YANWEI_DATABASE PGSQL_YANWEI_USER PGSQL_YANWEI_PASSWORD PGSQL_YANWEI_ENTER_ID'.split()
    print('missing names only',[n for n in names if not os.getenv(n,'').strip()])
    for rel in ('apps/cli/lib/bin.js','apps/web/dist/index.html','packages/bundle/web-app/lib/index.js','packages/bundle/web-app/dist/index.html'):
        file=H/rel
        if file.resolve()==file and file.is_file():print(rel,'sha256 prefix',hashlib.sha256(file.read_bytes()).hexdigest()[:16])

if __name__=='__main__':
    preflight()
    web_manifest()
    if 'install' in sys.argv:install()
    try:code=verify()
    finally:preflight()
    sys.exit(code)

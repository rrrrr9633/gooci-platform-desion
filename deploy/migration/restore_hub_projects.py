"""Restore host project inputs in the standalone copy, then run the original full build."""
import json, os, re, subprocess as sp, sys, collections
from pathlib import Path
from migrate_hub_types import H, PROJECTS, PRIVATE, env

src=PROJECTS['ai-hub']
os.umask(0o077)
if any(p.resolve()!=p for p in (H,src)):raise ValueError('linked root')

def original(rel):
    p=src/rel
    if p.resolve()!=p or not p.is_file() or p.stat().st_nlink!=1 or p.stat().st_size>1500000:
        raise ValueError(str(rel))
    with os.fdopen(os.open(p,os.O_RDONLY|os.O_NOFOLLOW),'rb') as f:return f.read().decode()

def restore():
    added=[]
    for name in ('desktop-host','desktop'):
        base=src/'apps'/name
        if base.resolve()!=base or not base.is_dir():raise ValueError(name)
        for root,dirs,files in os.walk(base):
            here=Path(root)
            dirs[:]=[d for d in dirs if (here!=base or d=='src') and re.fullmatch('[a-zA-Z0-9_-]+',d) and d.lower() not in {'lib','build','dist','node_modules','test','tests','fixtures','examples','coverage','cache','data','sessions','secrets','credentials','out','logs'} and not (here/d).is_symlink()]
            for file in files:
                if here==base:
                    if not re.fullmatch(r'(?:package|tsconfig(?:\.[a-z-]+)?)\.json|(?:vite|electron.vite|tsdown)\.config\.ts|cordis\.patch\.ya?ml|index\.html',file):continue
                elif not re.fullmatch(r'[a-zA-Z0-9_-][a-zA-Z0-9._-]*\.(?:ts|tsx|mts|mjs|css|html|vue)',file) or re.search(r'(?i)(?:^|[.-])(?:spec|test|bench|fixture|mock|secret|private|credential|token|local)(?:[.-]|$)',file):continue
                rel=(here/file).relative_to(src); q=H/rel
                if q.resolve()!=q or q.is_symlink():raise ValueError(str(rel))
                if q.exists():continue
                body=original(rel)
                if PRIVATE.search(body) or re.search(r'node:test|\bvitest\b|\bdescribe\(|/Users/|file:/|\b(?:password|secret|token)\s*[:=]\s*[\x22\x27][^\x22\x27]+',body,re.I):
                    print('needs review',rel);continue
                q.parent.mkdir(parents=True,exist_ok=True)
                with q.open('x') as f:f.write(body)
                added.append(str(rel))
    print('workspace files added',len(added),added[:12])

def references():
    root=H/'packages/bundle/web-app'; file=root/'tsconfig.json'
    if file.resolve()!=file or file.stat().st_nlink!=1:raise ValueError('linked project')
    cfg=file.read_text(); data=json.loads(cfg)
    names={json.loads(m.read_text())['name']:m.parent for m in H.glob('packages/*/*/package.json') if m.resolve()==m}
    imports=set()
    for f in (root/'src').rglob('*.ts'):
        if f.resolve()==f and not f.name.endswith('.d.ts'):
            imports.update(re.findall(r'''(?:from\s*|import\s*\(?\s*)['"](@deepseek-ai/[^/'"]+)''',f.read_text()))
    existing={(root/item['path']).resolve() for item in data['references']}
    missing=sorted(os.path.relpath(names[i],root) for i in imports if i in names and names[i] not in existing and names[i]!=root)
    print('web direct imports',len(imports),'additional references',missing,'unresolved',sorted(imports-names.keys()))
    if not missing:return
    if cfg!=original(file.relative_to(H)):raise ValueError('preserving edited project file')
    anchor=re.search(r'"references"\s*:\s*\[',cfg).end()
    addition=''.join('\n    { "path": '+json.dumps(ref)+' },' for ref in missing)
    new=cfg[:anchor]+addition+cfg[anchor:]
    assert json.loads(new)['references'][len(missing):]==data['references']
    file.write_text(new)

def run(args):
    p=sp.run(args,cwd=H,env=env,stdout=sp.PIPE,stderr=sp.STDOUT,text=True,timeout=640)
    text=re.sub(r'\x1b\[[0-9;]*m','',p.stdout).replace(str(H)+'/', '').replace(str(src)+'/', '')
    lines=text.splitlines();errors=[s for s in lines if re.search(r'error TS\d+|Error:|ERR_|Cannot find|not found|Could not resolve|ENOENT|[Ff]ailed to|[Uu]nresolved|\[ERROR\]',s)]
    print(args[:4],p.returncode,'TS errors',collections.Counter(re.findall(r'error TS\d+',text)))
    for s in dict.fromkeys([l for l in lines if l.startswith('$ ')][:18]+errors[:18]+errors[-3:]+lines[-6:]):
        if not PRIVATE.search(s) and not re.search('password|token|secret|credential|https?://',s,re.I):print(s[:300])
    if p.returncode:raise SystemExit(p.returncode)

if __name__=='__main__':
    if 'restore' in sys.argv:restore()
    if 'refs' in sys.argv:references()
    if 'install' in sys.argv:run(['pnpm','install','--frozen-lockfile','--ignore-scripts','--offline'])
    if 'build' in sys.argv:
        rev=sp.run(['git','--no-optional-locks','rev-parse','--verify','HEAD'],cwd=src,env={**env,'GIT_CONFIG_NOSYSTEM':'1','GIT_CEILING_DIRECTORIES':str(src.parent)},capture_output=True,text=True,check=True).stdout.strip()
        if not re.fullmatch('[a-f0-9]{40}',rev):raise ValueError('source revision')
        env['DSH_CLIENT_COMMIT_HASH']=rev
        run(['pnpm','run','build'])

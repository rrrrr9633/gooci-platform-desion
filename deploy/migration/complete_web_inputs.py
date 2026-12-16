"""Complete referenced Web inputs and expose the existing session event to declaration consumers."""
from verify_hub_projects import H, src, env, original, PRIVATE, sources, verify
from pathlib import Path
import json, os, re, sys, subprocess as sp


def add(rel):
    path=H/rel
    if path.resolve()!=path or path.is_symlink():raise ValueError('link')
    if path.exists():return
    data=original(rel)
    if PRIVATE.search(data) or re.search(r'node:test|\bvitest\b|\bdescribe\(|/Users/|file:/|\b(?:password|secret|token)\s*[:=]\s*[\x22\x27][^\x22\x27]+',data,re.I):
        print('needs review',rel);return
    path.parent.mkdir(parents=True,exist_ok=True)
    with path.open('x') as out:out.write(data)
    print('restored',rel)


def web():
    for rel in ('website/docs.ts','packages/api/session-controller/src/client/sessions/history-records.ts','apps/web/product-isolation.ts'):
        add(rel)
    base=src/'apps/web'
    if base.resolve()!=base:raise ValueError('link')
    for root,dirs,files in os.walk(base):
        path=Path(root)
        dirs[:]=[d for d in dirs if (path!=base or d=='src') and re.fullmatch('[a-zA-Z0-9_-]+',d) and d.lower() not in {'lib','build','dist','node_modules','test','tests','fixtures','examples','coverage','cache','data','sessions','secrets','credentials','out','logs'} and not (path/d).is_symlink()]
        for f in files:
            if path==base:
                if not re.fullmatch(r'(?:package|tsconfig(?:\.[a-z-]+)?)\.json|(?:vite|tsdown)\.config\.ts|cordis\.patch\.ya?ml|index\.html|build\.ts',f):continue
            elif not re.fullmatch(r'[a-zA-Z0-9_-][a-zA-Z0-9._-]*\.(?:ts|tsx|mts|mjs|css|html|vue)',f) or re.search(r'(?i)(?:^|[.-])(?:spec|test|bench|fixture|mock|secret|private|credential|token|local)(?:[.-]|$)',f):continue
            add((path/f).relative_to(src))


def event():
    rel=Path('packages/api/session-controller/src/index.ts');path=H/rel
    if path.resolve()!=path or path.stat().st_nlink!=1:raise ValueError('index path')
    old=original(rel); source=path.read_text()
    # Side-effect imports are emitted into .d.ts, unlike value imports used only inside implementations.
    # The commands module is already loaded by the controller. Preserve its evaluation order.
    pattern=r'''(?m)^import [^;\n]+ from ['"]\./commands\.ts['"][ \t]*$'''
    anchor=re.search(pattern,old)
    addition="\n// Keep the default workspace event visible to consumers of the generated declarations.\nimport './commands.ts'\n"
    if anchor:
        updated=old[:anchor.end()]+addition+old[anchor.end():]
    else:
        updated=old.rstrip()+'\n'+addition
    if source not in (old,updated):raise ValueError('preserve user edits')
    if source==old and "import './commands.ts'" not in source:
        if 'api-session/default-cwd' not in (path.parent/'commands.ts').read_text():raise ValueError('missing session event')
        path.write_text(updated);print('published existing session event via declaration import')
    print('session controller declaration-visible import',"import './commands.ts'" in path.read_text())


def diagnose():
    for rel in ('scripts/build.ts','packages/bundle/web-app/src/gooci-employee-origin.ts','packages/bundle/web-app/src/gooci-dot-env.ts','packages/api/session-controller/src/index.ts','packages/api/session-controller/lib/index.d.ts','apps/web/product-isolation.ts','website/docs.ts','apps/web/vite.config.ts'):
        p=H/rel
        if p.resolve()!=p or not p.is_file():continue
        names=[]
        for s in p.read_text().splitlines():
            if re.search(r'runScript\(|\bcommands\.ts|api-session/default-cwd|\.port\b|\.hostname\b|\.protocol\b|\benv\.[A-Z_]+|^import .* from [\x27\x22]\.',s) and not PRIVATE.search(s) and not re.search(r'password|secret|credential|token|https?://',s,re.I):names.append(s[:150])
        print(rel,names[:12])
    for f in ('packages/api/terminal-controller/src/index.ts','packages/client/connection/src/rpc-host.ts'):
        a=original(f).splitlines();b=(H/f).read_text().splitlines()
        print('updated',f,[s[:220] for s in b if s not in a and not PRIVATE.search(s)][:4])
    for f in ('tsconfig.host.json','tsconfig.client.json','package.json','pnpm-lock.yaml'):
        if (H/f).exists():print(f,'unchanged:',(H/f).read_text()==original(f) if f!='pnpm-lock.yaml' else (H/f).stat().st_size==(src/f).stat().st_size)

if __name__=='__main__':
    web();event();sources();diagnose();sys.exit(verify())

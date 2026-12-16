"""Complete only build inputs explicitly referenced by standalone production projects."""
from restore_hub_projects import H, src, env, original, PRIVATE
from pathlib import Path
import re, json, os, sys, subprocess as sp, collections


def host_refs():
    rel=Path('packages/bundle/web-app/tsconfig.json'); cfg=H/rel
    if cfg.resolve()!=cfg or cfg.stat().st_nlink!=1:raise ValueError('project path')
    base=original(rel); anchor=re.search(r'"references"\s*:\s*\[',base).end()
    def amended(refs):
        return base[:anchor]+''.join('\n    { "path": "../../'+s+'" },' for s in refs)+base[anchor:]
    interim=amended(['api/session-controller','client/connection','core/tools','util/values'])
    target=amended(['api/session-controller/tsconfig.host.json','core/tools','util/values'])
    paths=[(cfg.parent/r['path']).resolve() for r in json.loads(target)['references']]
    if len(set(paths))!=len(paths) or not all(p.is_relative_to(H) and p.exists() for p in paths):raise ValueError('references')
    if cfg.read_text() not in (base,interim,target):raise ValueError('preserve edited web project')
    if cfg.read_text()!=target:cfg.write_text(target)
    print('web project: host references validated',len(paths))


def restore(rel):
    rel=Path(rel); dest=H/rel; source=src/rel
    if rel.is_absolute() or '..' in rel.parts or dest.resolve()!=dest or source.resolve()!=source or dest.exists() or not source.is_file():return False
    if not re.fullmatch(r'(?:packages/[\w-]+/[\w-]+|apps/[\w-]+)/src/(?:[\w-]+/)*[\w-]+(?:\.[\w-]+)*\.(?:ts|tsx|css|vue|mjs|html)',str(rel)):return False
    if re.search(r'(?i)(?:^|[./-])(?:tests?|__tests__|spec|bench|mock|fixture[s]?|private|cache|secrets?|tokens?|credentials?|local|data|logs?|history|samples?|examples?|d\.ts)(?:[./-]|$)',str(rel)):return False
    if 'sessions' in rel.parts and '/src/client/sessions/' not in str(rel):return False
    body=original(rel)
    if PRIVATE.search(body) or re.search(r'node:test|\bvitest\b|\bdescribe\(|/Users/|file:/|\b(?:password|secret|token)\s*[:=]\s*[\x22\x27][^\x22\x27]+',body,re.I):
        print('held for review',rel);return False
    dest.parent.mkdir(parents=True,exist_ok=True)
    with dest.open('x') as out:out.write(body)
    return True


def sources():
    files=[p for g in ('packages/*/*/src','apps/*/src') for base in H.glob(g) if base.resolve()==base for p in base.rglob('*') if p.suffix in {'.ts','.tsx','.vue','.mjs'} and not p.name.endswith('.d.ts') and p.resolve()==p and p.is_file()]
    added=[];missing=set()
    for file in files:
        for name in re.findall(r'''(?:from\s*|import\s*\(?\s*|require\(\s*)['"](\.[./][\w./-]+\.(?:ts|tsx|mjs|css|vue|html))['"]''',file.read_text()):
            p=Path(os.path.normpath(file.parent/name))
            if not p.is_relative_to(H) or p.exists():continue
            rel=p.relative_to(H)
            if restore(rel):
                added.append(str(rel));files.append(p)
            else:missing.add(str(rel))
    print('import closure',len(files),'added',len(added),added[:20],'remaining',sorted(missing)[:14])


def verify():
    if (src/'.git').is_symlink() or not (src/'.git').is_dir():raise ValueError('source metadata')
    rev=sp.run(['git','--no-optional-locks','rev-parse','--verify','HEAD'],cwd=src,env={**env,'GIT_CONFIG_NOSYSTEM':'1','GIT_CEILING_DIRECTORIES':str(src.parent)},capture_output=True,text=True,check=True).stdout.strip()
    if not re.fullmatch('[a-f0-9]{40}',rev):raise ValueError('source revision')
    env['DSH_CLIENT_COMMIT_HASH']=rev
    r=sp.run(['pnpm','run','build'],cwd=H,env=env,stdout=sp.PIPE,stderr=sp.STDOUT,text=True,timeout=780)
    text=re.sub(r'\x1b\[[0-9;]*m','',r.stdout).replace(str(H)+'/', '').replace(str(src)+'/', '')
    lines=text.splitlines();ts=re.findall(r'error TS\d+',text)
    print('full build exit',r.returncode,'TypeScript errors',collections.Counter(ts),'CLI lib/bin.js', (H/'apps/cli/lib/bin.js').is_file())
    hits=[n for n,s in enumerate(lines) if re.search(r'error TS\d+|Error:|ERR_|Cannot find|not found|[Cc]ould not resolve|ENOENT|[Ff]ailed to|[Uu]nresolved|[Ee][Rr][Rr][Oo][Rr]|does not exist|[Mm]issing',s)]
    print('bad TS projects',collections.Counter(re.findall(r"not listed within the file list of project '([^']+)'",text)).most_common(10))
    print('missing TS modules',collections.Counter(re.findall(r"Cannot find module '([\w@./-]+)'",text)).most_common(20))
    show=[s for s in lines if s.startswith('$ ')][:20]+[lines[n] for n in hits[:16]]
    if hits:show+=lines[max(0,hits[0]-2):hits[0]+8]+lines[max(0,hits[-1]-10):hits[-1]+2]
    show+=lines[-8:]
    for s in dict.fromkeys(show):
        if not PRIVATE.search(s) and not re.search('password|token|secret|credential|https?://',s,re.I):print(s[:300])
    return r.returncode or int(bool(ts))

if __name__=='__main__':
    host_refs();sources();sys.exit(verify())

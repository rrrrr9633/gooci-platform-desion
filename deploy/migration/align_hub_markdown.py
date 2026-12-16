"""Unify declared Markdown type dependencies in the copy, then check a frozen install and the unmodified production build."""
import hashlib, json, re, sys
from verify_hub_projects import H, src, verify
from verify_web_build import preflight, install


def align():
    lock='pnpm-lock.yaml'
    local=H/lock
    upstream=src/lock
    if any(p.resolve()!=p or not p.is_file() or p.stat().st_nlink!=1 for p in (local,upstream)):
        raise ValueError('unexpected lock path')
    base=upstream.read_text()
    prefix, snapshots=base.split('\nsnapshots:\n')
    key='micromark-util-types'
    for version in ('2.0.2','2.0.3'):
        if '  '+key+'@'+version+':' not in prefix:raise ValueError('missing package pin')
    # A snapshot can include a peer suffix. Resolve its manifest through the
    # actual workspace consumer rather than encoding the pnpm store directory.
    targets={'micromark-extension-gfm@3.0.0':'micromark-extension-gfm',
             'mdast-util-from-markdown@2.0.3(supports-color@9.4.0)':'mdast-util-from-markdown'}
    edges={}
    for ident,package in targets.items():
        version=ident.split('@',1)[1].split('(',1)[0]
        manifest=H/'packages/client/ui-primitives/node_modules'/package/'package.json'
        fallback=H/'node_modules/.pnpm'
        if manifest.is_file():candidates=[manifest]
        else:candidates=list(fallback.glob(package+'@'+version+'*/node_modules/'+package+'/package.json'))
        if not candidates:raise ValueError('no installed manifest for '+package)
        for path in candidates:
            if not path.resolve().is_relative_to(H):raise ValueError('external package link')
            meta=json.loads(path.read_text())
            if meta['name']!=package or meta['version']!=version:raise ValueError('unexpected version of '+package)
            constraint=meta.get('dependencies',{}).get(key,'')
            if not re.fullmatch(r'(?:\^2(?:\.0(?:\.[0-3])?)?|~2\.0(?:\.[0-3])?)',constraint):
                raise ValueError('incompatible or unverified type dependency for '+package)
            edges[ident]=constraint
    print('validated semver requirements',edges)
    def amended(names):
        parts=re.split(r'(?m)(?=^  \S)',snapshots)
        found=[]
        for n,part in enumerate(parts):
            if not part.strip():continue
            ident=part.splitlines()[0].strip().rstrip(':').strip("'")
            if ident not in names:continue
            parts[n],count=re.subn(r'(?m)^      micromark-util-types: 2\.0\.2$', '      micromark-util-types: 2.0.3',part)
            if count!=1:raise ValueError('unrecognized snapshot '+ident)
            found.append(ident)
        if sorted(found)!=sorted(names):raise ValueError('missing or duplicate snapshot')
        return prefix+'\nsnapshots:\n'+''.join(parts)
    previous=amended({'micromark-extension-gfm@3.0.0'})
    updated=amended(set(targets))
    actual=local.read_text()
    if actual not in (base,previous,updated):raise ValueError('preserve independently edited lockfile')
    if actual!=updated:local.write_text(updated)
    print('aligned Markdown dependency edges',len(edges),'lock sha256 prefix',hashlib.sha256(local.read_bytes()).hexdigest()[:16])


def web_assets():
    for rel in ('apps/web/dist/index.html','apps/web/lib/index.html','apps/web/build/index.html','packages/bundle/web-app/dist/index.html'):
        path=H/rel
        if path.resolve()!=path or not path.is_file():continue
        html=path.read_text()
        urls=re.findall(r'''(?:src|href)=["'](?:\./|/)?(assets/[\w./-]+\.(?:css|js))["']''',html)
        present=bool(urls) and all((path.parent/u).resolve().is_relative_to(path.parent) and (path.parent/u).is_file() for u in urls)
        print('Web entry',rel,'sha256',hashlib.sha256(path.read_bytes()).hexdigest()[:16],'local JS/CSS links',len(urls),'present',present)
    print('root build and type-check scripts unchanged',all((src/p).read_bytes()==(H/p).read_bytes() for p in ('package.json','tsconfig.host.json','tsconfig.client.json','scripts/build.ts')))

if __name__=='__main__':
    preflight()
    align()
    if 'install' in sys.argv:install()
    try:
        code=verify()
        if not code:web_assets()
    finally:preflight()
    sys.exit(code)

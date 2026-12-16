"""Complete the reviewed UI and CLI source set and install PG-only deployment settings."""
from import_standalone import ROOT, PROJECTS, PRIVATE, CODE, okname, accept
from pathlib import Path
import hashlib, json, os, stat, re

Y=ROOT/'yanwei-platform'; H=ROOT/'ai-hub'
os.umask(0o077)
if ROOT.resolve()!=ROOT or Path(__file__).resolve().parent!=ROOT/'deploy'/'migration': raise ValueError('root')
counts={}

def add(dest,data):
    if dest.resolve()!=dest or dest.is_symlink() or ROOT not in dest.parents:raise ValueError(dest)
    dest.parent.mkdir(parents=True,exist_ok=True)
    if dest.exists():
        if dest.stat().st_nlink!=1 or not dest.is_file() or dest.read_bytes()!=data:raise FileExistsError(dest)
        return
    with dest.open('xb') as out:out.write(data)
    category=dest.relative_to(ROOT).parts[:2]
    counts[category]=counts.get(category,0)+1

def source(root,rel):
    f=root/rel
    if f.resolve()!=f or f.is_symlink() or not f.is_file() or f.stat().st_nlink!=1 or root not in f.parents: raise ValueError(rel)
    with os.fdopen(os.open(f,os.O_RDONLY|os.O_NOFOLLOW),'rb') as s:return s.read().decode()

# Navigation metadata is part of the frontend router, not an export of tenant records.
y=PROJECTS['yanwei-platform']
for f in (Y/'frontend/src').rglob('*'):
    if f.suffix in ('.js','.vue','.ts'):
        for name in re.findall(r'''(?:from|import)\s*['"](?:\.\./|\./|@/)*data/([\w.-]+)''',f.read_text()):
            print('navigation import',f.name,name)
            if name not in ('navFallback','navFallback.js'):continue
            p=Path('frontend/src/data/navFallback.js'); t=source(y,p)
            if PRIVATE.search(t) or re.search(r'(?i)https?://|\b(?:password|token|customerName|phone|price|qty|material|orderNo)\s*:',t):raise ValueError('review nav')
            add(Y/p,t.encode())

h=PROJECTS['ai-hub']
reviewed={'packages/host/webserver/src/index.ts','packages/client/ui-chat/src/client/chat/AssistantMarkdown.tsx',
'packages/experimental/webworker-runtime/src/module-system/module-loader.ts','packages/experimental/webworker-runtime/src/module-system/posix-path.ts',
'packages/experimental/webworker-runtime/src/node/builtin_modules/implemented/url.ts','patches/@yao-pkg__pkg@6.21.0.patch',
'scripts/verify-default-product-isolation.ts','scripts/bundle-input-isolation.ts'}
for rel in sorted(reviewed):
    # Protocol parsing code may include file URL syntax, but no project paths or external file dependencies.
    t=source(h,rel)
    if PRIVATE.search(re.sub(r'file:/+', '',t)) or re.search(r'file:/{1,3}(?:Users|home|tmp|opt|var)/|(?:from|import)\s*[\'\"]file:',t):
        print('held',rel); continue
    add(H/rel,t.encode())
for top in ('apps/cli','packages','vendor','native','scripts'):
    if (h/top).resolve()!=h/top:raise ValueError(top)
    for base,dirs,files in os.walk(h/top,followlinks=False):
        b=Path(base); rel=b.relative_to(h)
        dirs[:]=[d for d in dirs if (okname(d) or (d=='lib' and 'src' in rel.parts)) and not (b/d).is_symlink()]
        for f in files:
            p=rel/f
            if not okname(f) or (H/p).exists() or (b/f).is_symlink():continue
            if top=='apps/cli':
                if not (f=='package.json' or re.fullmatch('tsconfig[^/]*.json',f) or p.suffix in CODE or f=='cordis.patch.yml'):continue
            elif not ('lib' in rel.parts and 'src' in rel.parts and p.suffix in CODE or
                      (f in ('tsconfig.build.json','rollup.config.ts','cordis.patch.yaml') or p.suffix in ('.ts','.mjs') and len(p.parts)<=4 and 'scripts' in p.parts)):
                continue
            text=source(h,p)
            if PRIVATE.search(text):print('held',p); continue
            add(H/p,text.encode())

add(Y/'backend/src/main/resources/application.properties',b'''server.port=20008
server.address=127.0.0.1
spring.datasource.driver-class-name=org.postgresql.Driver
spring.datasource.url=jdbc:postgresql://${PGSQL_YANWEI_HOST}:${PGSQL_YANWEI_PORT}/${PGSQL_YANWEI_DATABASE}
spring.datasource.username=${PGSQL_YANWEI_USER}
spring.datasource.password=${PGSQL_YANWEI_PASSWORD}
spring.sql.init.mode=never
spring.flyway.enabled=false
spring.liquibase.enabled=false
mybatis-plus.configuration.map-underscore-to-camel-case=true
mybatis-plus.global-config.db-config.id-type=auto
app.cors-origins=http://127.0.0.1:20007
app.launch-secret=${PGSQL_LAUNCH_SECRET}
app.require-handoff=true
app.enter-id=${PGSQL_YANWEI_ENTER_ID}
app.hub-url=http://127.0.0.1:20009
''')
add(Y/'frontend/vite.standalone.mjs',b'''import { defineConfig, mergeConfig } from 'vite'
import config from './vite.config.js'

export default defineConfig(async env => {
  const base = await (typeof config === 'function' ? config(env) : config)
  const bind = { host: '127.0.0.1', strictPort: true, port: 20007,
    proxy: { '/api': { target: 'http://127.0.0.1:20008', changeOrigin: false } } }
  return { ...base, base: '/', server: bind, preview: bind }
})
''')
print('added',counts)
print('cli bin:',json.loads((H/'apps/cli/package.json').read_text())['bin'])
print('frontend base config:',[s.strip()[:120] for s in (Y/'frontend/vite.config.js').read_text().splitlines() if 'port:' in s or 'target:' in s or 'base:' in s or 'proxy:' in s])
print('order form prefilled fields:',[(p.name,len(re.findall(r'''reactive\(\{[^}]*?dwgNo:\s*['"][^'"]+''',p.read_text()))) for p in (Y/'frontend/src/packages/order').glob('*.vue')])

"""Build standalone copies using project-local temporary directories, never the live services."""
import subprocess as sp, os, sys, tempfile, re, zipfile, hashlib, json, pathlib, collections
from import_standalone import ROOT, SQL, KEY, PROJECTS, PRIVATE, accept, okname

Y=ROOT/'yanwei-platform'; H=ROOT/'ai-hub'; B=Y/'backend'; F=Y/'frontend'

def run(path,*cmd,limit=120):
    print(path.name,*cmd[:5],flush=True)
    try:
        result=sp.run(cmd,env=env,cwd=path,stdout=sp.PIPE,stderr=sp.STDOUT,timeout=limit,text=True,errors='replace')
    except (sp.TimeoutExpired,FileNotFoundError) as ex:
        print(type(ex).__name__); return False
    out=result.stdout.splitlines()
    lines=[s for s in out if 'ERROR' in s or 'ERR_' in s or 'warning' in s.lower() or 'failed' in s.lower() or 'error' in s.lower()][:7]
    for line in dict.fromkeys(lines+out[-6:]):
        if not PRIVATE.search(line) and 'token' not in line.lower() and 'password' not in line.lower(): print(line[:250])
    print('exit',result.returncode)
    return result.returncode==0

def diagnostic():
    pom=(B/'pom.xml').read_text()
    print('Build:',re.findall(r'<(?:artifactId|proc|java.version|lombok.version)>([^<>]+)<',pom))
    print('frontend manifests:',[x.name for x in F.iterdir() if x.is_file()])
    print('source build configs:',[x.name for x in (PROJECTS['yanwei-platform']/'frontend').iterdir() if x.name.startswith(('vite.config.','tsconfig.'))])
    for p in (B/'src/main/java').rglob('*.java'):
        text=p.read_text()
        for s in re.findall(r'@Value\("\$\{([\w.-]+)|@ConfigurationProperties\((?:prefix\s*=\s*)?"([\w.-]+)',text): print(p.name,'property',''.join(s))
        if re.search('CommandLineRunner|ApplicationRunner|@PostConstruct|DbType\\.|@SpringBootApplication',text): print('bootstrap:',p.name)
    for p in (F/'src').rglob('*'):
        if p.suffix not in ('.js','.vue','.ts'):continue
        for line in p.read_text().splitlines():
            if re.search(r'w1713|drawings/|localhost:\d|127\.0\.0\.1:\d|baseURL:',line,re.I) and not PRIVATE.search(line): print(p.relative_to(F),line[:130])
    for root,dirs,files in os.walk(PROJECTS['ai-hub']):
        base=pathlib.Path(root); rel=base.relative_to(PROJECTS['ai-hub'])
        dirs[:]=[d for d in dirs if okname(d) and not (base/d).is_symlink() and (rel.parts or d in ('packages','native','vendor','scripts','patches'))]
        for f in files:
            path=base/f
            if okname(f) and accept('ai-hub',rel/f) and not path.is_symlink() and path.is_file() and not (H/rel/f).exists():
                matches=PRIVATE.findall(path.read_text(errors='replace'))
                print('excluded:',f,['URL syntax' if m.startswith(('file:','portal:')) else 'other' for m in matches[:2]])
    print('hub workspace', (H/'pnpm-workspace.yaml').read_text().splitlines()[:12]);print('hub build files',[p.name for p in H.iterdir() if p.is_file()])
    for path in H.glob('packages/*/*/package.json'):
        obj=json.loads(path.read_text())
        if 'dsh' in obj.get('bin',{}):print('cli',path.relative_to(H),obj['bin'])
    for path in H.glob('packages/bundle/web-app/*.yml'):
        for line in path.read_text().splitlines():
            if re.search(r'webserver|\bport:|\bhost:',line) and not PRIVATE.search(line): print(path.name,line[:100])

def backend():
    java=list((B/'src').rglob('*.java')); text='\n'.join(p.read_text() for p in java)
    lower=KEY.replace('"ID"','"id"')
    if text.count(lower)!=27 or KEY in text or SQL.search(text+(B/'pom.xml').read_text()): raise ValueError('failed SQL or key audit')
    print('source: 27 lower-case generated keys, no rejected SQL')
    run(B,'mvn','-v')
    if not run(B,'mvn','-o','-B','-ntp','-Dmaven.compiler.proc=full','package'):return False
    jar,=(B/'target').glob('yanwei-platform-*.jar')
    with zipfile.ZipFile(jar) as z:
        drivers=[p for p in z.namelist() if re.search('mysql|mariadb|postgresql|/h2-',p,re.I)]
        print('drivers',drivers,'sha256',hashlib.sha256(jar.read_bytes()).hexdigest()[:16])
        if len(drivers)!=1 or 'postgresql-' not in drivers[0]:raise ValueError('unexpected drivers')
        keys=0
        for p in java:
            if lower not in p.read_text():continue
            b=z.read('BOOT-INF/classes/'+str(p.relative_to(B/'src/main/java').with_suffix('.class')))
            if b'TableId;' not in b or b'\x01\x00\x02id' not in b:raise ValueError(p.name)
            keys+=1
        print('compiled key entities:',keys)
    return keys==27

def frontend():
    if not (F/'node_modules').exists() and not run(F,'npm','ci','--ignore-scripts','--no-audit','--no-fund','--fetch-retries=1'): return False
    return run(F,'npm','run','build')

def hub():
    if not run(H,'pnpm','--version'): return False
    if not run(H,'pnpm','install','--frozen-lockfile','--ignore-scripts','--store-dir='+str(tmp/'store'),'--reporter=append-only','--fetch-retries=1',limit=240):return False
    return run(H,'pnpm','run','build',limit=420)

if __name__=='__main__':
    os.umask(0o077)
    if ROOT.resolve()!=ROOT or any(p.is_symlink() for p in (Y,H,B,F,B/'target',F/'node_modules',H/'node_modules')):raise ValueError('unexpected root')
    tmp=pathlib.Path(tempfile.mkdtemp(prefix='standalone-build-',dir=ROOT))
    env=dict(PATH=os.environ['PATH'],HOME=str(tmp),TMPDIR=str(tmp),XDG_CACHE_HOME=str(tmp/'cache'),XDG_CONFIG_HOME=str(tmp/'config'),XDG_DATA_HOME=str(tmp/'data'),CI='true',PNPM_HOME=str(tmp/'pnpm'),npm_config_cache=str(tmp/'npm'),npm_config_userconfig='/dev/null',NODE_DISABLE_COMPILE_CACHE='1',MAVEN_OPTS='-Djava.io.tmpdir='+str(tmp)+' -XX:-UsePerfData')
    if os.getenv('JAVA_HOME'):env['JAVA_HOME']=os.environ['JAVA_HOME']
    actions={'diag':diagnostic,'backend':backend,'frontend':frontend,'hub':hub}
    results={k:actions[k]() for k in sys.argv[1:]}
    print(results);sys.exit(int(False in results.values()))

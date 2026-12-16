"""Isolated workspace checks. No preview, database, publish or global package configuration."""
from pathlib import Path
import hashlib, json, os, re, shutil, subprocess, sys, tempfile

D = Path(__file__).absolute().parent
R = D.parent
TARGETS = ('gooci/frontend','gooci/backend','yanwei-platform/frontend','yanwei-platform/backend','ai-hub')


def require(ok, message):
    if not ok:
        raise ValueError(message)


HUB = R/'ai-hub'
GROUP = HUB/'packages/credentials'
PACKAGES = frozenset({'credentials', 'credentials-local', 'authorization'})


def inputs(folder, names):
    folder = Path(folder)
    skip = set()
    for name in names:
        path = folder/name
        if folder == GROUP and name not in PACKAGES:
            skip.add(name)
            continue
        if path == GROUP or folder == GROUP:
            require(not path.is_symlink() and path.is_dir(), 'invalid credentials source directory')
            continue
        if name in {'.dsh-build','.git','.hg','.npmrc','.yarnrc','.pnpm-store','.mvn','node_modules','.cache','.vite','.npm-cache','node-compile-cache','coverage','__pycache__','.turbo','.generated'} or name.endswith(('.tsbuildinfo','.map','.log','.class','.pyc','.jar','.db','.pem','.p12','.jks','.key')):
            skip.add(name)
        elif name.lower().startswith('.env') or re.search(r'(?i)^(credentials|secrets?|id_rsa)(\.|$)',name):
            if not source_module(path):
                skip.add(name)
        elif path.is_symlink():
            raise ValueError('source link')
        elif name in ('target','dist','lib'):
            if HUB in path.parents:
                if 'package.json' in names and 'src' in names and name in ('dist','lib'):
                    skip.add(name)
            elif name != 'lib' or ('src' in names and 'package.json' in names):
                skip.add(name)
        elif any(name.endswith(ext) and name[:-len(ext)]+'.ts' in names for ext in ('.js','.d.ts')):
            skip.add(name)
    return skip


SETTINGS_MODULE = Path('packages/api/settings-controller/src/credentials.ts')


def source_module(path):
    if path.name not in {'credentials.ts', 'credentials.tsx', 'credentials.mts', 'credentials.cts'} or HUB not in path.parents:
        return False
    rel = path.relative_to(HUB)
    if not re.fullmatch(r'packages/[a-z0-9-]+/[a-z0-9-]+/src/credentials\.(?:tsx?|[cm]ts)', rel.as_posix()):
        return False
    require(not any(p.is_symlink() for p in (path, *path.parents) if HUB in p.parents), 'source module link')
    require(path.is_file() and path.stat().st_nlink == 1, 'not a standalone source file')
    if rel == SETTINGS_MODULE:
        return True
    # Other packages must directly import or re-export the module from their entry point.
    entry = path.with_name('index.ts')
    if entry.is_symlink() or not entry.is_file() or entry.stat().st_nlink != 1:
        return False
    return bool(re.search(r'''\bfrom\s+['"]\./''' + re.escape(path.name) + r'''['"]''', entry.read_text()))


def check_hub_inputs(tree):
    module = tree/SETTINGS_MODULE
    require(not module.is_symlink() and module.is_file(), 'missing '+str(SETTINGS_MODULE))
    group = tree/'packages/credentials'
    require({p.name for p in group.iterdir()} == PACKAGES, 'unexpected credentials group')
    for name in sorted(PACKAGES):
        for item in ('package.json','tsconfig.json'):
            path = group/name/item
            require(path.is_file() and not path.is_symlink(), 'missing '+str(path.relative_to(tree)))
        require((group/name/'src').is_dir(), 'missing source: '+name)
    print('ai-hub isolated inputs OK:', SETTINGS_MODULE, ', '.join(sorted(PACKAGES)), flush=True)


def run(label, work, *, formal=False):
    src=R/label
    require(src.resolve()==src,'source link')
    home=work/'home'; home.mkdir()
    if formal:
        require(src == HUB, 'formal build only supports ai-hub')
        tree = src
    else:
        tree=work/'project'
        shutil.copytree(src, tree, ignore=inputs, symlinks=True)
    require(not (tree/'node_modules').exists() and not (tree/'target').exists(), 'dirty tree')
    if src == HUB and not formal:
        check_hub_inputs(tree)
    env=dict(PATH=os.pathsep.join(p for p in os.get_exec_path() if p.startswith('/') and 'node_modules' not in p and '/Desktop/' not in p), HOME=str(home), TMPDIR=str(home), XDG_CACHE_HOME=str(home/'cache'), XDG_DATA_HOME=str(home/'data'), XDG_CONFIG_HOME=str(home/'config'), COREPACK_HOME=str(home/'corepack'), PNPM_HOME=str(home/'pnpm'), npm_config_userconfig=os.devnull, npm_config_globalconfig=str(home/'global.npmrc'), npm_config_cache=str(home/'npm'), npm_config_fetch_retries='1', NODE_DISABLE_COMPILE_CACHE='1', CI='true', LANG='en_US.UTF-8', MAVEN_SKIP_RC='true')
    def command(stage, args, cwd=tree):
        proc=subprocess.run(args,cwd=cwd,env=env,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=500)
        out=proc.stdout.decode(errors='replace')
        print(label,stage,proc.returncode,flush=True)
        if proc.returncode:
            diagnostics = re.findall(r"\b(TS5083|TS6053): (?:Cannot read file|File) '([a-zA-Z0-9_./@+-]+\.(?:json|tsx?|mts|cts))'", out)
            for code, filename in dict.fromkeys(diagnostics):
                print(label, code, filename, flush=True)
            lines=[s for s in out.splitlines() if re.search(r'\[ERROR\]|ERR_|error\b|failed|not found|missing|cannot |unable |^fatal:|TS\d+|ENOENT|ELIFECYCLE|invalid|not exist|exception|unsupported',s,re.I)]
            for line in (lines[:10] or out.splitlines()[-12:]):
                if not re.search('token|password|credential|secret|authorization|jdbc:|://.*@',line,re.I):
                    print(re.sub(r'https?://\S+','[remote]',line)[:320])
            raise ValueError(stage)
        return out
    if src.name=='backend':
        settings=home/'settings.xml';settings.write_text('<settings/>')
        env['MAVEN_OPTS']=f'-Duser.home={home} -Djava.io.tmpdir={home} -XX:-UsePerfData'
        from xml.etree import ElementTree
        major = ElementTree.parse(tree/'pom.xml').findtext('./{*}properties/{*}java.version', '').strip()
        require(re.fullmatch(r'[1-9]\d*',major),'missing java.version')
        if sys.platform=='darwin':
            env['JAVA_HOME']=subprocess.check_output(['/usr/libexec/java_home','-F','-v',major],env=env,text=True).strip()
        elif os.environ.get('JAVA_HOME'):
            env['JAVA_HOME']=os.environ['JAVA_HOME']
        if 'JAVA_HOME' in env:
            env['PATH']=str(Path(env['JAVA_HOME'])/'bin')+os.pathsep+env['PATH']
        version=command('JDK',['mvn','-v'])
        print(version.splitlines()[:3],flush=True)
        require(re.search(r'Java version: '+major+r'\b',version),'Maven does not use JDK '+major)
        command('package',['mvn','-B','-ntp','-s',str(settings),'-gs',str(settings),'-Dmaven.repo.local='+str(home/'m2'),'-Dmaven.compiler.proc=full','-DskipTests','-DskipITs','-Dmaven.clean.skip=true','package'])
        jars=list((tree/'target').glob('*.jar'))
        require(len(jars)==1,'unexpected jar count')
        if label=='gooci/backend':
            sys.path.insert(0,str(D))
            import extract
            print(label,'guard',extract.inspect(jars[0])[:16])
        return
    hub=label=='ai-hub'
    lock=tree/('pnpm-lock.yaml' if hub else 'package-lock.json')
    before=hashlib.sha256(lock.read_bytes()).digest()
    require(not any(v in lock.read_bytes() for v in (b'/Users/',b'file:/',b'verify-standalone-',b'standalone-build-')), 'nonportable lock')
    if hub:
        store = D/'ai-hub-store' if formal else home/'store'
        require(not store.is_symlink() and store.resolve() == store, 'linked package store')
        store.mkdir(mode=0o700, exist_ok=formal)
        baseline=os.environ.get('DSH_CLIENT_COMMIT_HASH','')
        require(re.fullmatch('[0-9a-f]{40}',baseline),'set DSH_CLIENT_COMMIT_HASH to the verified upstream commit')
        previous=src/'.dsh-build/client-build-environment.json'
        require(previous.resolve()==previous,'linked build record')
        if previous.exists():
            require(json.loads(previous.read_bytes())['environment']['DSH_CLIENT_COMMIT_HASH']==baseline[:7], 'previous build baseline mismatch')
        env['DSH_CLIENT_COMMIT_HASH']=baseline
        pm=json.loads((tree/'package.json').read_text())['packageManager'].split('@')[1].split('+')[0]
        require(re.fullmatch(r'\d+\.\d+\.\d+',pm),'pnpm version')
        tools=home/'pm'
        command('pnpm-bootstrap',['npm','install','--prefix',str(tools),'--ignore-scripts','--no-fund','--no-audit','--no-save','pnpm@'+pm],home)
        env['PATH']=str(tools/'node_modules/.bin')+os.pathsep+env['PATH']
        env['npm_config_store_dir']=str(store)
        require(command('pnpm-version',['pnpm','--version']).strip()==pm,'pnpm version unavailable')
        print('pnpm',pm,store.relative_to(R))
        command('install',['pnpm','install','--frozen-lockfile','--ignore-scripts','--store-dir='+str(store),'--fetch-retries=1','--reporter=append-only'])
        metadata=(tree/'node_modules/.modules.yaml').read_text()
        require(str(store) in metadata and 'verify-standalone-' not in metadata,'store mismatch')
        command('build',['pnpm','run','build'])
        record=json.loads((tree/'.dsh-build/client-build-environment.json').read_bytes())
        require(record['environment']['DSH_CLIENT_COMMIT_HASH']==baseline[:7],'built baseline mismatch')
        require((tree/'apps/web/dist/index.html').is_file(),'missing web page')
        print('ai-hub upstream',baseline[:7],'web and build record OK')
    else:
        command('npm-ci',['npm','ci','--ignore-scripts','--no-audit','--no-fund'])
        build=['npm','run','build']
        if label.startswith('yanwei') and (tree/'vite.standalone.mjs').exists():build+=['--','--config','vite.standalone.mjs']
        command('build',build)
        require((tree/'dist/index.html').is_file(),'missing dist')
    require(hashlib.sha256(lock.read_bytes()).digest()==before,'lock changed')


if __name__=='__main__':
    os.umask(0o077)
    require(D.resolve()==D,'linked deploy')
    labels=sys.argv[1:] or TARGETS
    require(set(labels)<=set(TARGETS),'unknown project')
    results={}
    for label in labels:
        try:
            with tempfile.TemporaryDirectory(dir=D,prefix='cold-') as d:
                run(label,Path(d))
            results[label]=True
        except Exception as e:
            print(label,type(e).__name__,str(e) if isinstance(e,ValueError) else getattr(e,'filename',None),flush=True)
            results[label]=False
    print('cold results',results)
    sys.exit(0 if all(results.values()) else 1)

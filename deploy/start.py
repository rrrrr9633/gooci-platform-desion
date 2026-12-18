"""Isolated, empty, disposable preview. Run after the Maven and Vite builds."""
from pathlib import Path
from http.client import HTTPConnection
import os, secrets, subprocess as sp, time, socket, hashlib, re, sys, zipfile

ROOT = Path(__file__).resolve().parent
os.chdir(ROOT)
os.umask(0o077)
LOCAL = '127.0.0.1'
DOCKER = ['docker', '--context', 'desktop-linux']

def docker(*args, sql=None, env=None):
    return sp.check_output([*DOCKER,*args], text=True, input=sql, env=env).strip()

def check_ports():
    cmd = ['lsof','-nP','-a','-iTCP:20005-20009','-sTCP:LISTEN']
    res = sp.run(cmd,capture_output=True,text=True)
    if res.returncode!=1 or res.stdout or res.stderr:
        raise SystemExit('Port check failed, no changes: '+res.stdout+res.stderr)
    for port in range(20005,20010):
        with socket.socket() as s:
            s.bind((LOCAL,port))
    print('lsof + bind: 20005-20009 free',flush=True)

def get(port,path):
    for _ in range(50):
        c=HTTPConnection(LOCAL,port,timeout=2)
        try:
            c.request('GET',path)
            r=c.getresponse()
            return r.status,r.read()
        except (OSError,ConnectionError):
            time.sleep(1)
        finally:
            c.close()
    raise RuntimeError(f'No HTTP response: {port}')

def database():
    name='gooci-pgsql-db-20006'
    cid=docker('run','--pull=never','--name',name,'--rm','-d',
        '-p','127.0.0.1:20006:20006','--tmpfs','/var/lib/postgresql/data:rw,size=512m',
        '--entrypoint','bash','postgres:17-bookworm','-ec',
        'export POSTGRES_PASSWORD=$(openssl rand -hex 38); test -n "$POSTGRES_PASSWORD"; exec docker-entrypoint.sh postgres -c listen_addresses=127.0.0.1')
    print('New isolated PG17',cid[:12],'no published DB port; temporary storage',flush=True)
    for _ in range(60):
        if sp.run([*DOCKER,'exec',cid,'pg_isready','-h',LOCAL,'-U','postgres'],stdout=sp.DEVNULL,stderr=sp.DEVNULL).returncode==0:
            break
        time.sleep(.5)
    else:
        raise RuntimeError('PostgreSQL not ready')
    pw=secrets.token_hex(32)
    # 数据库脚本经 stdin 送入 psql，不能依赖宿主机上的相对路径或 \ir。
    database = ROOT.parent / 'database'
    seeds = {
        'console_pg': ('gooci_console', 32, {'tm_sys_menu': 22, 'tm_app_catalog': 2}),
        'yanwei_pg': ('yanwei', 29, {'tm_nav_group': 5, 'tm_nav_item': 16, 'td_pf_role': 6}),
    }
    for db, (ns, total, expected) in seeds.items():
        cmd=['exec','-i','-u','postgres',cid,'psql','-X','-w','-qAt','-v','ON_ERROR_STOP=1']
        ddl=(database / f'{db}.sql').read_text()
        if db == 'console_pg':
            for part in ('catalog', 'access', 'openings', 'origins', 'grants'):
                ddl += '\n' + (database / f'console_ai_{part}.sql').read_text()
        docker(*cmd,'-d','postgres',sql=ddl)
        if db=='console_pg':
            docker(*cmd,'-d',db,sql=f"ALTER ROLE console_rw PASSWORD '{pw}';")
        # 逐表检查内置数据，同时确保没有预置企业、账号、授权或业务记录。
        result=docker(*cmd,'-d',db,sql=f'''SELECT format('SELECT %L, count(*) FROM %I.%I',tablename,schemaname,tablename)
FROM pg_tables WHERE schemaname='{ns}' ORDER BY tablename \\gexec
''')
        counts = {name: int(n) for name, n in (line.split('|') for line in result.splitlines() if line)}
        populated = {name: n for name, n in counts.items() if n}
        if len(counts) != total or populated != expected:
            raise RuntimeError(f'{db}: {len(counts)} tables, seed counts: {populated}')
        print(db,total,'tables,',sum(counts.values()),'seed rows',flush=True)
    return cid,pw

def backend():
    from extract import verified_jar
    try:
        jar = verified_jar()
    except Exception as error:
        raise SystemExit('No verified PostgreSQL release. Run python3 -B deploy/extract.py first.') from error
    print('JAR',jar.name,hashlib.sha256(jar.read_bytes()).hexdigest()[:16],flush=True)
    cid,pw=database()
    env=dict(os.environ,PGSQL_CONSOLE_PASSWORD=pw,PGSQL_JWT_SECRET=secrets.token_hex(48),PGSQL_LAUNCH_SECRET=secrets.token_hex(48))
    api=docker('run','--pull=never','-d','--name','gooci-pgsql-api-20006','--rm',
        '--network','container:'+cid,'--read-only','--tmpfs','/tmp:rw,size=128m',
        '-v',str(jar)+':/app.jar:ro','-e','PGSQL_CONSOLE_PASSWORD','-e','PGSQL_JWT_SECRET',
        '-e','PGSQL_LAUNCH_SECRET','-e','DSH_HOME=/tmp/dsh','-e','GOOCI_DELIVERY_EDITION=local',
        '-e','GOOCI_LOCAL_HARNESS_ORIGIN=http://127.0.0.1:20009','eclipse-temurin:21-jre',
        'java','-jar','/app.jar','--server.address=0.0.0.0',env=env)
    print('New API',api[:12],flush=True)
    code,_=get(20006,'/api/auth/me')
    print('API /api/auth/me',code,flush=True)
    if code>=500: raise RuntimeError('Backend unhealthy')
    return code

check_ports()
api_code=None
try:
    api_code=backend()
except Exception as err:
    print('API setup incomplete:',err,flush=True)
index=ROOT.parent/'gooci'/'frontend/dist/index.html'
if not index.is_file():
    raise SystemExit('Vite build missing')
with socket.socket() as s:
    s.bind((LOCAL,20005))
env={'HOME':str(ROOT),'PATH':os.environ['PATH'],'TMPDIR':str(ROOT),'npm_config_cache':str(ROOT/'.npm-cache')}
web=sp.Popen(['npm','run','preview'],cwd=ROOT.parent/'gooci'/'frontend',env=env)
status,content=get(20005,'/')
if web.poll() is not None or status!=200 or content!=index.read_bytes() or b'pgsql-standalone' not in content:
    raise RuntimeError('Index mismatch')
asset=re.search(rb'src="(/assets/[^"?]+\.js)"',content)[1].decode()
status,data=get(20005,asset)
if status!=200 or data!=(index.parent/asset[1:]).read_bytes():
    raise RuntimeError('Asset mismatch')
print('VERIFIED http://127.0.0.1:20005/ HTTP 200, index +',asset,'same bytes as dist; sha256',hashlib.sha256(data).hexdigest()[:16],flush=True)
if api_code:
    print('Vite /api/auth/me',get(20005,'/api/auth/me')[0],flush=True)
sys.exit(web.wait())

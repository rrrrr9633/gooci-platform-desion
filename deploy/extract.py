"""Build only this workbench: python3 -B deploy/extract.py. No external source imports or in-place packaging."""
from pathlib import Path
import hashlib, io, json, os, re, secrets, subprocess, sys, tempfile, zipfile

ROOT = Path(__file__).resolve().parent
BACKEND = ROOT.parent / 'gooci' / 'backend'
DOCKER = ['docker', '--context', 'desktop-linux']
BAD = re.compile(rb'mysql|mariadb|utf8mb4|\bh2\b|jdbc:(?!postgresql:)|on\s+duplicate\s+key|insert\s+ignore|ifnull\(|group_concat\(|last_insert_id\(|auto_increment|find_in_set\(|date_format\(', re.I)


def require(ok, what):
    if not ok:
        raise ValueError(what)


def inputs():
    result = {}
    for p in [BACKEND/'pom.xml', *sorted((BACKEND/'src').rglob('*'))]:
        require(p.resolve() == p, 'Source links are not permitted')
        if p.is_dir():
            continue
        name = p.relative_to(BACKEND).as_posix()
        require(name in ('pom.xml', 'src/main/resources/application.properties') or name.endswith('.java'), name)
        data = p.read_bytes()
        require(not BAD.search(data), 'Unexpected database syntax: '+name)
        result[name] = data
    return result


def inspect(jar):
    drivers = []
    with zipfile.ZipFile(jar) as z:
        require(z.testzip() is None, 'JAR integrity failure')
        require('BOOT-INF/classes/com/gooci/console/config/PostgreSqlOnly.class' in z.namelist(), 'Missing database guard')
        for name in z.namelist():
            if name.startswith('BOOT-INF/classes/'):
                require('KernelDataSeed' not in name and not BAD.search(z.read(name)), name)
            if name.startswith('BOOT-INF/lib/') and name.endswith('.jar'):
                require(not BAD.search(name.encode()), name)
                with zipfile.ZipFile(io.BytesIO(z.read(name))) as dep:
                    key = 'META-INF/services/java.sql.Driver'
                    if key in dep.namelist():
                        drivers.extend(s.split('#')[0].strip() for s in dep.read(key).decode().splitlines() if s.split('#')[0].strip())
    require(drivers == ['org.postgresql.Driver'], 'Unexpected JDBC providers')
    return hashlib.sha256(jar.read_bytes()).hexdigest()


def verified_jar():
    manifest = ROOT/'pg-release.json'
    require(not manifest.is_symlink() and manifest.is_file(), 'Invalid release manifest')
    meta = json.loads(manifest.read_text())
    digest = meta['sha256']
    require(isinstance(digest, str) and len(digest)==64 and all(c in '0123456789abcdef' for c in digest), 'Invalid release digest')
    rel = f'releases/{digest}/gooci-console-0.1.0.jar'
    require(meta['jar'] == rel, 'Invalid release path')
    jar = ROOT / rel
    require(not any(p.is_symlink() for p in (jar, jar.parent, jar.parent.parent)) and jar.is_file() and jar.resolve()==jar, 'Invalid release path')
    require(digest == inspect(jar), 'Release digest mismatch')
    return jar


def smoke(sources, jar):
    subprocess.run(['lsof','-nP','-a','-iTCP:20000-20009','-sTCP:LISTEN'],check=True)
    run = [*DOCKER,'run','--pull=never','--rm','--network','none','-i']
    env = dict(os.environ, PGSQL_CONSOLE_PASSWORD=secrets.token_hex(24), PGSQL_JWT_SECRET=secrets.token_hex(40), PGSQL_LAUNCH_SECRET=secrets.token_hex(32))
    for setting in ('url=jdbc:invalid:blocked', 'driver-class-name=invalid.Driver', 'hikari.jdbc-url=jdbc:invalid:blocked'):
        proc = subprocess.run([*run,'-v',str(jar)+':/app.jar:ro','-e','PGSQL_CONSOLE_PASSWORD','-e','PGSQL_JWT_SECRET',
            '-e','PGSQL_LAUNCH_SECRET','-e','DSH_HOME=/tmp/dsh','eclipse-temurin:21-jre','timeout','35','java','-jar','/app.jar',
            '--server.port=0','--spring.datasource.'+setting],env=env,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
        require(proc.returncode == 1 and (b'PostgreSQL datasource required' in proc.stdout or b'Alternate datasource settings' in proc.stdout), 'Guard check failed: '+setting.split('=')[0])
    print('3 rejected datasource overrides')
    source = next(v for k,v in sources.items() if k.endswith('/ToolUpsert.java')).decode()
    sql = (ROOT.parent/'database/console_pg.sql').read_text()+'\nBEGIN; SET LOCAL ROLE console_rw; SET LOCAL search_path=gooci_console;\n'
    for key in ['GENERAL','PUBLICATION','GRANT']:
        statement = source.split(key+'("""',1)[1].split('"""',1)[0]
        parts = statement.split('?')
        sql += 'PREPARE check_'+key+' AS '+parts[0]+''.join('$'+str(i)+p for i,p in enumerate(parts[1:],1))+';\n'
    sql += '''
EXECUTE check_general('e','a','0');
EXECUTE check_general('e','a','1');
EXECUTE check_publication('e','a','u');
UPDATE tm_tool_policy SET revision_no=7;
EXECUTE check_publication('e','a','v');
EXECUTE check_grant('id','e','u','a','before');
UPDATE tr_user_app_grant SET is_delete='1';
EXECUTE check_grant('other','e','u','a','after');
DO $$ BEGIN
IF (SELECT count(*) FROM tm_tool_policy WHERE general_flag='1' AND owner_id='v' AND revision_no=7)<>1 THEN RAISE EXCEPTION 'policy'; END IF;
BEGIN
  EXECUTE 'EXECUTE check_grant(''other'',''foreign'',''u'',''a'',''bad'')';
  RAISE EXCEPTION 'tenant isolation failed';
EXCEPTION WHEN unique_violation THEN NULL; END;
IF (SELECT count(*) FROM tr_user_app_grant WHERE id='id' AND ts_enter_id='e' AND is_delete='0' AND app_name='after')<>1 THEN RAISE EXCEPTION 'grant'; END IF;
END $$;
ROLLBACK;
'''
    subprocess.run([*run,'-u','postgres','--tmpfs','/var/lib/postgresql/data:rw,mode=1777','--entrypoint','bash','postgres:17-bookworm','-ec',
        '''export PGDATA=/var/lib/postgresql/data/probe
initdb -D "$PGDATA" --auth-local=trust --auth-host=reject >/dev/null
pg_ctl -D "$PGDATA" -o "-k /tmp -c listen_addresses=''" -l /tmp/pg.log -w start >/dev/null
psql -h /tmp -Xq -v ON_ERROR_STOP=1 -d postgres'''],input=sql,text=True,check=True)
    print('PG17 socket-only policy, publication, grant and tenant checks passed; rolled back')


if __name__ == '__main__':
    require(len(sys.argv)==1, 'External extraction disabled')
    os.umask(0o077)
    files = inputs()
    work = Path(tempfile.mkdtemp(prefix='pg-build-',dir=ROOT))
    for name,data in files.items():
        p = work/name
        p.parent.mkdir(exist_ok=True,parents=True)
        p.write_bytes(data)
    subprocess.run(['mvn','-o','-B','-Dmaven.clean.skip=true','verify'],cwd=work,check=True,
        env=dict(os.environ,MAVEN_OPTS='-XX:-UsePerfData -Djava.io.tmpdir='+str(work)))
    jar, = work.glob('target/*.jar')
    digest = inspect(jar)
    print(jar,digest,'org.postgresql.Driver only',flush=True)
    smoke(files,jar)
    store = ROOT/'releases'/digest
    require(not store.parent.is_symlink() and not store.is_symlink(), 'Invalid release store')
    store.mkdir(parents=True, exist_ok=True)
    artifact = store/'gooci-console-0.1.0.jar'
    require(not artifact.is_symlink(), 'Invalid release file')
    if not artifact.exists():
        with artifact.open('xb') as out:
            out.write(jar.read_bytes())
        artifact.chmod(0o444)
    require(inspect(artifact) == digest, 'Invalid release copy')
    jar = artifact
    release = work/'release.json'
    release.write_text(json.dumps({'jar': str(jar.relative_to(ROOT)), 'sha256':digest})+'\n')
    release.replace(ROOT/'pg-release.json')
    print('Verified',verified_jar())

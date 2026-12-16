"""Verify the copied Yanwei jar against a new PostgreSQL 17 instance with no published ports."""
import os, re, subprocess as sp, tempfile, time, zipfile, hashlib
from pathlib import Path
from import_standalone import ROOT, SQL

os.umask(0o077)
B=ROOT/'yanwei-platform/backend'; ddl=ROOT/'database/yanwei_pg.sql'
jar,=(B/'target').glob('yanwei-platform-*.jar')
if any(p.resolve()!=p for p in (ROOT,B,jar,ddl)):raise ValueError('paths')
audit=re.compile(r'(?i)\b(?:replace\s+into|show\s+(?:tables|databases)|tinyint|mediumint|longtext|unsigned|zerofill|engine\s*=|sql_calc_found_rows|straight_join|binary\s+\w+|curdate|curtime|utc_timestamp|datediff|yearweek|from_unixtime|json_unquote|json_contains|json_arrayagg|json_objectagg|concat_ws_mysql|convert_tz|regexp_like_mysql|rand|locate|instr|field|if)\s*\(|\b(?:tinyint|unsigned|auto_increment|longtext|mediumint|zerofill)\b|\b(?:replace\s+into|insert\s+ignore|on\s+duplicate\s+key|engine\s*=|limit\s+(?:#\{[^}]+\}|\d+|\?)\s*,)|<=>')
files=[B/'pom.xml',ddl]+[p for p in (B/'src/main').rglob('*') if p.suffix in {'.java','.xml','.sql','.properties','.yaml','.yml'}]
found=[]
for p in files:
    if p.resolve()!=p:raise ValueError(p.name)
    for n,line in enumerate(p.read_text().splitlines(),1):
        hit=SQL.search(line) or audit.search(line)
        if hit and not (p.suffix=='.java' and hit.group().lower().strip(' (') in ('if','field') and not re.search('(?i)select |insert |update |delete |where |order by|@Select|@Update|@Insert|@Delete|\.last\\(|\.apply\\(',line)):
            found.append((p.name,n,hit.group()[:35]))
print('SQL audit',len(files),'files; review',len(found),found[:16])
# Only the table definitions are required. Never pass a dump, psql commands, data, or reset statements.
all_ddl=ddl.read_text()
tables=re.findall(r'(?ims)^\s*CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?[\w."]+\s*\([^;]*?\)\s*;',all_ddl)
print('isolated create table statements',len(tables))
if len(tables)!=29 or any('\\' in t or re.search(r'(?i)\b(?:insert|delete|update|truncate|copy|drop|program)\b\s+(?:into|table|from|program)',t) for t in tables):raise ValueError('review create statements')
schema='\n'.join(tables)
D=['docker','--context','desktop-linux']
def call(args,data=None,t=80):
    result=sp.run(args,timeout=t,capture_output=True,input=data,text=True)
    if result.returncode:
        print('failure:',args[0],result.returncode,result.stderr[-1100:]);raise RuntimeError('verification')
    return result.stdout.strip()
with tempfile.TemporaryDirectory(prefix='yanwei-pg17-',dir=ROOT) as d:
    d=Path(d)
    with zipfile.ZipFile(jar) as z:
        cls=[]
        for name in z.namelist():
            if name.startswith(('BOOT-INF/classes/com/yanwei/','BOOT-INF/lib/')) and name.endswith(('.class','.jar')) and '..' not in Path(name).parts:
                z.extract(name,d)
                if name.endswith('Mapper.class') and '$' not in name:cls.append(name[17:-6].replace('/','.'))
    print('jar',hashlib.sha256(jar.read_bytes()).hexdigest()[:16],'mappers',len(cls),'first',cls[:1])
    src=d/'PgCheck.java'
    src.write_text('''import java.sql.*;
import java.util.*;
import com.baomidou.mybatisplus.core.*;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.*;
import com.baomidou.mybatisplus.annotation.IdType;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
class PgCheck {
 public static void main(String[] args)throws Exception {
  var ds=new UnpooledDataSource("org.postgresql.Driver","jdbc:postgresql://127.0.0.1:5432/pgprobe","postgres",null);
  var cfg=new MybatisConfiguration(new Environment("probe",new JdbcTransactionFactory(),ds));
  Map<Class<?>,Class<?>> m=new LinkedHashMap<>();
  for(String name:args){var cl=Class.forName(name);if(!BaseMapper.class.isAssignableFrom(cl))continue;
   cfg.addMapper(cl); var g=cl.getGenericInterfaces()[0];
   if(g instanceof java.lang.reflect.ParameterizedType pt && pt.getActualTypeArguments()[0] instanceof Class<?> ent)m.put(cl,ent);}
  // AUTO keys must come from PostgreSQL. A client-generated key invalidates this test.
  com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils.getGlobalConfig(cfg)
      .setIdentifierGenerator(entity -> { throw new AssertionError("client-generated ID"); });
  var sf=new MybatisSqlSessionFactoryBuilder().build(cfg);
  var ok=new TreeSet<String>();int failed=0;
  try(var sess=sf.openSession(false)){
   var c=sess.getConnection();if(c.getMetaData().getDatabaseMajorVersion()!=17 || c.getAutoCommit())throw new AssertionError();
   for(var pair:m.entrySet()){
    var e=pair.getValue();var info=TableInfoHelper.getTableInfo(e);if(info==null||info.getIdType()!=IdType.AUTO)continue;
    var table=info.getTableName();if(!table.matches("[a-zA-Z0-9_]+")||!info.getKeyColumn().equals("id"))throw new AssertionError(table);
    try(var st=c.createStatement()){
     var row=e.getConstructor().newInstance();var meta=cfg.newMetaObject(row);
     if(meta.getValue("id")!=null)throw new AssertionError();
     try(var rs=st.executeQuery("select column_name from information_schema.columns where table_schema='public' and table_name=lower('"+table+"') and is_nullable='NO' and column_default is null and column_name<>'id'")){
      while(rs.next())for(var f:info.getFieldList())if(f.getColumn().equalsIgnoreCase(rs.getString(1))){
       Object v=switch(f.getPropertyType().getSimpleName()){
        case "Integer","int"->1;case "Long","long"->1L;case "Boolean","boolean"->true;case "BigDecimal"->java.math.BigDecimal.ONE;
        case "LocalDate"->java.time.LocalDate.now();case "LocalDateTime"->java.time.LocalDateTime.now();case "Date"->new java.util.Date();
        default->f.getColumn().toLowerCase().endsWith("json")?"[]":"x";};meta.setValue(f.getProperty(),v);}}
     BaseMapper mapper=(BaseMapper)sess.getMapper(pair.getKey());if(mapper.insert(row)!=1)throw new AssertionError();
     Number key=(Number)meta.getValue("id");if(key==null||key.longValue()<1)throw new AssertionError();
     try(var rs=st.executeQuery("select id from "+table)){if(!rs.next()||rs.getLong(1)!=key.longValue()||rs.next())throw new AssertionError();}
     sess.rollback(true);try(var rs=st.executeQuery("select count(*) from "+table)){rs.next();if(rs.getLong(1)!=0)throw new AssertionError();}
     ok.add(table);
    }catch(Throwable t){failed++;sess.rollback(true);while(t.getCause()!=null)t=t.getCause();System.out.println(table+" "+t.getClass()+" "+String.valueOf(t.getMessage()).split("\\n")[0]);}
   }
  }
  System.out.println("PG17: inserted, key returned, read back and rolled back="+ok.size()+" failures="+failed);
  if(ok.size()!=27||failed!=0)System.exit(1);
 }
}''')
    cp=str(d/'BOOT-INF/classes')+':'+str(d/'BOOT-INF/lib/*')
    call(['javac','-J-XX:-UsePerfData','-J-Djava.io.tmpdir='+str(d),'-proc:none','-cp',cp,str(src)])
    print('preflight',re.findall(r':(2000\d) ',call(['lsof','-nP','-a','-iTCP:20000-20009','-sTCP:LISTEN'])))
    tag='yanwei-check-'+os.urandom(10).hex()
    cid=call(D+['run','--pull=never','--rm','--detach','--name',tag,'--network=none','--tmpfs','/var/lib/postgresql/data:rw,size=256m','-e','POSTGRES_HOST_AUTH_METHOD=trust','-e','POSTGRES_DB=pgprobe','postgres:17-bookworm','postgres','-c','listen_addresses=127.0.0.1'])
    if not re.fullmatch('[0-9a-f]{64}',cid):raise RuntimeError('unexpected container')
    try:
        ps=D+['exec','-i',cid,'psql','-X','-qAt','-h','127.0.0.1','-U','postgres','-d','pgprobe','-v','ON_ERROR_STOP=1']
        for _ in range(60):
            if sp.run(D+['exec',cid,'pg_isready','-h','127.0.0.1','-U','postgres','-d','pgprobe'],capture_output=True).returncode==0:break
            time.sleep(.5)
        else:raise RuntimeError('temporary PostgreSQL startup failed')
        print('server',call(ps,'show server_version;'))
        call(ps,schema)
        print('tables',call(ps,"select count(*) from pg_tables where schemaname='public';"))
        unit=sp.run(D+['run','--rm','--pull=never','--network=container:'+cid,'--read-only','--tmpfs','/tmp','--mount','type=bind,src='+str(d)+',dst=/probe,readonly','eclipse-temurin:21-jre','java','-XX:-UsePerfData','-cp','/probe:/probe/BOOT-INF/classes:/probe/BOOT-INF/lib/*','PgCheck',*sorted(cls)],capture_output=True,text=True,timeout=100)
        print(unit.stdout[-2200:],unit.stderr[-900:]);print('remaining rows',call(ps,"select sum(n_live_tup) from pg_stat_user_tables;"))
        if unit.returncode or found:raise SystemExit(1)
    finally:
        if call(D+['inspect','--format','{{.Name}}',cid])=='/'+tag:
            call(D+['stop','--time','8',cid]); print('temporary PG removed',not call(D+['ps','-aq','--filter','id='+cid]))

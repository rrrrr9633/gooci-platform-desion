package io.dsh.runtime.sdk;

import io.dsh.runtime.contract.*;
import io.dsh.runtime.contract.DataModel.*;
import io.dsh.runtime.control.*;
import io.dsh.runtime.engine.*;
import io.dsh.runtime.persistence.*;
import io.dsh.runtime.migration.*;
import java.nio.file.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

/** Actual authorized remote PostgreSQL; all created schemas/roles are unique and cleaned. One schema per application environment. */
@EnabledIfEnvironmentVariable(named="DSH_REMOTE_PG_TESTS",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RemoteDataSdkTest {
    static final Set<String> SCOPES=Set.of("tenant:read","tenant:create","member:read","member:write","app:read","app:create",
            "app:manage","action:execute","datasource:manage","schema:manage","data:read","data:write");
    final String suffix=UUID.randomUUID().toString().replace("-","");
    final String schema="dsh_rt_test_p2_"+suffix;
    final String objectPrefix="dsh_rt_test_"+suffix.substring(0,8)+"_";
    final String tenantCode="p2"+suffix.substring(8,18),otherTenantCode="p2"+suffix.substring(18,28);
    DataSource ds; JdbcTemplate jdbc; ControlService control; DataResourceService data; SecretCipher cipher;
    ConnectionPools pools; Path key; boolean created;
    UUID alice,bob,tenant,otherTenant,app,otherApp,otherTenantApp,source;
    RequestActor admin,bobApp;
    BindingView binding,otherBinding,prodBinding,foreignBinding;
    DataAccess access;

    @BeforeAll void setup() throws Exception {
        if(!"192.168.0.223".equals(System.getenv().getOrDefault("DB_MASTER_HOST","192.168.0.223")))throw new IllegalStateException("Authorized remote host required");
        String password=System.getenv("DB_MASTER_PASSWORD");
        if(password==null||password.isBlank())throw new IllegalStateException("DB_MASTER_PASSWORD required");
        ds=new DriverManagerDataSource("jdbc:postgresql://192.168.0.223:5432/gooci_dsh_apps?stringtype=unspecified&connectTimeout=3&socketTimeout=15",
                System.getenv().getOrDefault("DB_MASTER_USERNAME","postgres"),password);
        jdbc=new JdbcTemplate(ds);
        jdbc.execute("CREATE SCHEMA "+DataRules.quote(schema));created=true;
        Flyway.configure().dataSource(ds).schemas(schema).defaultSchema(schema).createSchemas(false).locations("classpath:db/control").load().migrate();
        control=new ControlService(ds,schema);
        key=Files.createTempFile("dsh-p2-key-",".bin");Files.setPosixFilePermissions(key,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        byte[] bytes=new byte[32];new java.security.SecureRandom().nextBytes(bytes);Files.write(key,bytes);cipher=new SecretCipher(key);
        pools=new ConnectionPools();
        data=new DataResourceService(ds,schema,control,cipher,new DataProperties(true,key,null,objectPrefix),pools);
        alice=control.ensurePrincipal("test",suffix+"alice","Alice");bob=control.ensurePrincipal("test",suffix+"bob","Bob");
        tenant=control.createTenant(actor(alice,null,null),"P2 tenant",tenantCode).id();
        otherTenant=control.createTenant(actor(alice,null,null),"P2 other tenant",otherTenantCode).id();
        admin=actor(alice,tenant,null);
        app=control.createApp(admin,tenant,"Orders","orders").id();otherApp=control.createApp(admin,tenant,"Other app","other-app").id();
        var foreignAdmin=actor(alice,otherTenant,null);
        otherTenantApp=control.createApp(foreignAdmin,otherTenant,"Foreign app","orders").id();
        source=data.register(admin,tenant,new DataResourceService.RegisterSource("remote","192.168.0.223",5432,"gooci_dsh_apps",
                System.getenv().getOrDefault("DB_MASTER_USERNAME","postgres"),password,"disable")).id();
        var foreignSource=data.register(foreignAdmin,otherTenant,new DataResourceService.RegisterSource("remote","192.168.0.223",5432,"gooci_dsh_apps",
                System.getenv().getOrDefault("DB_MASTER_USERNAME","postgres"),password,"disable"));
        binding=data.bind(admin,tenant,app,source,Environment.dev);
        otherBinding=data.bind(admin,tenant,otherApp,source,Environment.dev);
        prodBinding=data.bind(admin,tenant,app,source,Environment.prod);
        foreignBinding=data.bind(foreignAdmin,otherTenant,otherTenantApp,foreignSource.id(),Environment.dev);
        for(var b:List.of(binding,otherBinding,prodBinding,foreignBinding)){
            var a=actor(alice,b.tenantId(),null);
            data.createResource(a,b.tenantId(),b.appId(),b.id(),definition("orders"));
            data.createResource(a,b.tenantId(),b.appId(),b.id(),definition("items"));
        }
        control.addMember(admin,tenant,bob,TenantRole.MEMBER);
        control.grantApp(admin,tenant,app,bob,AppRole.EDITOR);bobApp=actor(bob,tenant,app);
        access=data.resolve(admin,tenant,app,binding.id(),true);
    }
    /** The shared login role switched to the application's runtime role for the rest of the session, as a session does per transaction. */
    private static Connection asApplication(DataAccess access) throws SQLException {
        var c=access.credentials().connect();
        try(var s=c.createStatement()){s.execute("SET ROLE "+DataRules.quote(access.role()));}
        return c;
    }
    @AfterAll void cleanup() throws Exception {
        if(pools!=null)pools.close();
        if(created){
            var schemas=jdbc.queryForList("SELECT schema_name FROM "+table("data_bindings"),String.class);
            var roles=new ArrayList<>(jdbc.queryForList("SELECT runtime_role FROM "+table("data_bindings"),String.class));
            roles.addAll(jdbc.queryForList("SELECT owner_role FROM "+table("data_bindings"),String.class));
            for(String name:schemas){assertTrue(name.startsWith(objectPrefix));jdbc.execute("DROP SCHEMA IF EXISTS "+DataRules.quote(name)+" CASCADE");}
            for(String name:roles){assertTrue(name.startsWith(objectPrefix));jdbc.execute("DROP ROLE IF EXISTS "+DataRules.quote(name));}
            assertTrue(data.executorRole().startsWith(objectPrefix));
            jdbc.execute("DROP ROLE IF EXISTS "+DataRules.quote(data.executorRole()));
            jdbc.execute("DROP SCHEMA "+DataRules.quote(schema)+" CASCADE");
            assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM pg_roles WHERE rolname LIKE ?",Integer.class,objectPrefix+"%"));
        }
        if(key!=null)Files.deleteIfExists(key);
    }

    @Test void credentialsAreEncryptedAndBoundToIdentityAndTargetsAreAllowlisted(){
        String stored=jdbc.queryForObject("SELECT secret_ciphertext FROM "+table("data_sources")+" WHERE id=?",String.class,source);
        assertTrue(stored.startsWith("v1."));assertFalse(stored.contains(System.getenv("DB_MASTER_PASSWORD")));
        assertThrows(IllegalStateException.class,()->cipher.decrypt(stored,"another-tenant"));
        String view=DataJson.write(data.sources(admin,tenant));
        assertFalse(view.contains("secret"));assertFalse(view.contains("ciphertext"));assertFalse(view.contains("password"));
        assertEquals(true,data.test(admin,tenant,source).get("connected"));
        denied(ErrorCode.VALIDATION_ERROR,()->data.rotateCredential(admin,tenant,source,"invalid-"+UUID.randomUUID()));
        assertEquals(stored,jdbc.queryForObject("SELECT secret_ciphertext FROM "+table("data_sources")+" WHERE id=?",String.class,source));
        data.rotateCredential(admin,tenant,source,System.getenv("DB_MASTER_PASSWORD"));
        assertNotEquals(stored,jdbc.queryForObject("SELECT secret_ciphertext FROM "+table("data_sources")+" WHERE id=?",String.class,source));
        assertEquals(true,data.test(admin,tenant,source).get("connected"));
        denied(ErrorCode.FORBIDDEN,()->data.register(admin,tenant,new DataResourceService.RegisterSource("bad","127.0.0.1",5432,"postgres","postgres","x","disable")));
        denied(ErrorCode.FORBIDDEN,()->data.sources(bobApp,tenant));
    }
    @Test void schemaAndRoleIsolationIsEnforcedByPostgresNotOnlyCatalog() throws Exception {
        assertEquals(objectPrefix+tenantCode+"_orders_dev",binding.schema(),"one readable schema per application environment");
        assertEquals(objectPrefix+tenantCode+"_other_app_dev",otherBinding.schema());
        assertEquals(objectPrefix+tenantCode+"_orders_prod",prodBinding.schema());
        assertEquals(objectPrefix+otherTenantCode+"_orders_dev",foreignBinding.schema(),"app codes are unique per tenant only");
        assertEquals(binding.schema()+"_app",binding.role());
        assertEquals("orders",access.resources().get("orders").table(),"tables are named after their entities");
        assertEquals(binding.id(),data.bind(admin,tenant,app,source,Environment.dev).id());
        assertEquals("READY",data.createResource(admin,tenant,app,binding.id(),definition("orders")).state());
        var sibling=data.resolve(admin,tenant,otherApp,otherBinding.id(),true);
        var foreign=data.resolve(actor(alice,otherTenant,null),otherTenant,otherTenantApp,foreignBinding.id(),true);
        assertEquals(data.executorRole(),access.credentials().username(),"one shared login role, never the application's");
        assertEquals(binding.role(),access.role());
        try(var c=asApplication(access);var s=c.createStatement()){
            assertThrows(SQLException.class,()->s.executeQuery("SELECT id FROM "+qualified(sibling,"orders")));
            assertThrows(SQLException.class,()->s.executeQuery("SELECT id FROM "+qualified(foreign,"orders")));
            assertThrows(SQLException.class,()->s.execute("CREATE TABLE "+DataRules.quote(access.schema())+".forbidden(id int)"));
            assertThrows(SQLException.class,()->s.execute("SET ROLE postgres"));
            assertThrows(SQLException.class,()->s.executeQuery("SELECT * FROM "+table("principals")));
            assertThrows(SQLException.class,()->s.executeQuery("SELECT * FROM "+DataRules.quote(access.schema())+"._dsh_app"));
            assertThrows(SQLException.class,()->s.executeQuery("SELECT secret FROM "+qualified(access,"orders")));
            assertThrows(SQLException.class,()->s.execute("UPDATE "+qualified(access,"orders")+" SET server_note='bad'"));
        }
        denied(ErrorCode.NOT_FOUND,()->data.resolve(admin,tenant,app,otherBinding.id(),false));
        denied(ErrorCode.FORBIDDEN,()->data.resolve(admin,otherTenant,otherTenantApp,foreignBinding.id(),false));
    }
    @Test void theSharedLoginRoleOnlySwitchesAndApplicationRolesCannotLogIn() throws Exception {
        var login=jdbc.queryForMap("SELECT rolsuper,rolcreaterole,rolcreatedb,rolbypassrls,rolinherit,rolcanlogin FROM pg_roles WHERE rolname=?",data.executorRole());
        assertEquals(Map.of("rolsuper",false,"rolcreaterole",false,"rolcreatedb",false,"rolbypassrls",false,"rolinherit",false,"rolcanlogin",true),login);
        for(var b:List.of(binding,otherBinding,prodBinding,foreignBinding))
            assertFalse(jdbc.queryForObject("SELECT rolcanlogin FROM pg_roles WHERE rolname=?",Boolean.class,b.role()),b.role());
        try(var c=access.credentials().connect();var s=c.createStatement()){
            assertThrows(SQLException.class,()->s.executeQuery("SELECT id FROM "+qualified(access,"orders")),"no table privilege without SET ROLE");
            assertThrows(SQLException.class,()->s.execute("SET ROLE postgres"));
        }
        if(jdbc.queryForObject("SELECT current_setting('server_version_num')::int",Integer.class)>=160000)
            assertEquals(Map.of("inherit_option",false,"set_option",true),jdbc.queryForMap("SELECT m.inherit_option,m.set_option FROM pg_auth_members m"
                    +" JOIN pg_roles r ON r.oid=m.roleid JOIN pg_roles u ON u.oid=m.member WHERE r.rolname=? AND u.rolname=?",binding.role(),data.executorRole()));
        assertEquals("retired",jdbc.queryForObject("SELECT secret_ciphertext FROM "+table("data_bindings")+" WHERE id=?",String.class,binding.id()));
    }
    @Test void aBindingFromBeforeTheSharedLoginRoleIsConvertedOnFirstUse() {
        // As provisioned before M5: a LOGIN runtime role, not granted to the shared login role.
        jdbc.execute("ALTER ROLE "+DataRules.quote(otherBinding.role())+" LOGIN");
        jdbc.execute("REVOKE "+DataRules.quote(otherBinding.role())+" FROM "+DataRules.quote(data.executorRole()));
        jdbc.update("UPDATE "+table("data_bindings")+" SET executor_ready=false WHERE id=?",otherBinding.id());
        var sibling=data.resolve(admin,tenant,otherApp,otherBinding.id(),true);
        assertTrue(data.execute(admin,tenant,otherApp,otherBinding.id(),false,s->s.select("orders",Query.all())).isEmpty());
        assertFalse(jdbc.queryForObject("SELECT rolcanlogin FROM pg_roles WHERE rolname=?",Boolean.class,sibling.role()));
        assertTrue(jdbc.queryForObject("SELECT executor_ready FROM "+table("data_bindings")+" WHERE id=?",Boolean.class,otherBinding.id()));
    }
    @Test void crudSupportsTypedValuesVersioningAndParameterizesInjection() {
        String name="quoted'; DROP SCHEMA public CASCADE; --"+UUID.randomUUID();
        var row=write(s->s.insert("orders",values(name,3)));
        UUID id=UUID.fromString((String)row.get("id"));
        assertFalse(row.containsKey("secret"));
        assertFalse(row.containsKey("created_by"),"rows have no platform owner");
        assertEquals("12.34000000",row.get("price"));
        assertEquals(1,read(s->s.select("orders",query("name",name))).size());
        assertEquals(1,write(s->s.updateIfVersion("orders",id,1,Map.of("quantity",4))).intValue());
        denied(ErrorCode.CONFLICT,()->write(s->s.updateIfVersion("orders",id,1,Map.of("quantity",5))));
        assertEquals(4,((Number)read(s->s.get("orders",id)).get("quantity")).intValue());
        assertEquals(1,write(s->s.delete("orders",List.of(new Condition("id",Operator.EQ,id.toString())))).intValue());
        assertNull(read(s->s.get("orders",id)));
    }
    @Test void fieldPoliciesApplyToReadsWritesAndRawRoleQueries() throws Exception {
        String name="fields-"+UUID.randomUUID();var row=write(s->s.insert("orders",values(name,1)));
        try(var c=asApplication(access)){
            try(var p=c.prepareStatement("SELECT name FROM "+qualified(access,"orders")+" WHERE id=?")){p.setObject(1,UUID.fromString((String)row.get("id")));try(var rs=p.executeQuery()){assertTrue(rs.next());}}
            try(var p=c.prepareStatement("INSERT INTO "+qualified(access,"orders")+" (id,name,quantity,server_note) VALUES (?,?,?,?)")){
                p.setObject(1,UUID.randomUUID());p.setString(2,"forged");p.setInt(3,1);p.setString(4,"bad");
                assertThrows(SQLException.class,p::executeUpdate);
            }
        }
        denied(ErrorCode.FORBIDDEN,()->read(s->s.select("orders",new Query(null,List.of("secret"),null,null,null))));
        denied(ErrorCode.FORBIDDEN,()->write(s->s.update("orders",Map.of("server_note","bad"),List.of(new Condition("id",Operator.EQ,row.get("id"))))));
        denied(ErrorCode.VALIDATION_ERROR,()->write(s->s.insert("orders",Map.of("version",3,"name","forged"))));
        denied(ErrorCode.FORBIDDEN,()->read(s->s.select("orders",query("secret","hidden"))));
    }
    @Test void missingWhereAndUnsafeIdentifiersCannotReachSql(){
        denied(ErrorCode.VALIDATION_ERROR,()->write(s->s.update("orders",Map.of("quantity",2),null)));
        denied(ErrorCode.VALIDATION_ERROR,()->write(s->s.delete("orders",List.of())));
        denied(ErrorCode.VALIDATION_ERROR,()->read(s->s.select("public.orders",Query.all())));
        denied(ErrorCode.VALIDATION_ERROR,()->read(s->s.select("orders",query("name OR true --","x"))));
        denied(ErrorCode.VALIDATION_ERROR,()->read(s->s.select("orders",new Query(null,null,null,101,null))));
    }
    @Test void javascriptTwoTableWritesCommitAndShareOneDatabaseTransaction() {
        String name="commit-"+UUID.randomUUID();
        var result=run("export default ctx => ctx.tx(db => {const a=db.insert('orders',{name:'"+name+"',quantity:1}); const b=db.insert('items',{name:'"+name+"',quantity:2}); return {a:a.id,b:b.id};})",false);
        assertNotNull(result.result().get("a"));
        var ids=List.of(UUID.fromString(result.result().get("a").asText()),UUID.fromString(result.result().get("b").asText()));
        String sql="SELECT xmin::text FROM "+qualified(access,"orders")+" WHERE id=? UNION ALL SELECT xmin::text FROM "+qualified(access,"items")+" WHERE id=?";
        var xmin=jdbc.queryForList(sql,String.class,ids.get(0),ids.get(1));
        assertEquals(2,xmin.size());assertEquals(xmin.getFirst(),xmin.getLast(),"Both rows must have one transaction id");
        assertEquals(1,read(s->s.select("orders",query("name",name))).size());
    }
    @Test void allFatalPathsRollbackEvenWhenJavascriptCatchesErrors() {
        for(String tail:List.of(
                "ctx.db.insert('items',{name:n,quantity:1}); throw new Error('second step');",
                "try {ctx.db.insert('items',{quantity:1});} catch(e) {} return 1;",
                "try {ctx.db.insert('items',{name:undefined});} catch(e) {} return 1;",
                "try {ctx.fail();} catch(e) {} return 1;",
                "return Promise.resolve(1);",
                "Promise.resolve().then(()=>{throw new Error('ignored rejection');}); return 1;",
                "Promise.resolve().then(()=>ctx.db.insert('items',{name:n,quantity:1})).catch(()=>{}); return 1;",
                "return {bad:()=>1};",
                "try {ctx.tx(async db=>db.insert('items',{name:n,quantity:1}));} catch(e) {} return 1;",
                "try {ctx.tx(()=>ctx.tx(()=>1));} catch(e) {} return 1;")){
            String name="rollback-"+UUID.randomUUID();
            String script="export default ctx=>{const n='"+name+"'; ctx.db.insert('orders',{name:n,quantity:1}); "+tail+"}";
            assertThrows(RuntimeException.class,()->run(script,false),tail);
            assertTrue(read(s->s.select("orders",query("name",name))).isEmpty(),tail);
            assertTrue(read(s->s.select("items",query("name",name))).isEmpty(),tail);
        }
    }
    @Test void timeoutAndReadonlyFailureRollbackAndConnectionIsReusable() {
        String name="timeout-"+UUID.randomUUID();
        assertThrows(RuntimeException.class,()->run("export default ctx=>{ctx.db.insert('orders',{name:'"+name+"',quantity:1});while(true){}}",false));
        assertTrue(read(s->s.select("orders",query("name",name))).isEmpty());
        assertThrows(RuntimeException.class,()->run("export default ctx=>ctx.db.insert('orders',{name:'readonly',quantity:1})",true));
        assertEquals(42,run("export default ()=>42",true).result().asInt());
        try(var session=new BusinessSession(pools,access,false,500)){
            Thread.sleep(600);
            denied(ErrorCode.RESOURCE_LIMIT,()->session.insert("orders",values("expired",1)));
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}
    }
    @Test void conditionalDecrementCannotOversellUnderConcurrentTransactions() throws Exception {
        var row=write(s->s.insert("orders",values("stock-"+UUID.randomUUID(),3)));
        var filter=List.of(new Condition("id",Operator.EQ,row.get("id")));
        try(var executor=Executors.newFixedThreadPool(2)){
            var jobs=new ArrayList<Callable<Integer>>();
            for(int i=0;i<8;i++)jobs.add(()->{
                try(var session=new BusinessSession(pools,access,false,5000)) {
                    int affected=session.decrementIfEnough("orders",filter,"quantity",1);
                    session.commit(affected);return affected;
                }
            });
            int successes=0;for(var result:executor.invokeAll(jobs))successes+=result.get();
            assertEquals(3,successes);
        }
        assertEquals(0,((Number)read(s->s.get("orders",UUID.fromString((String)row.get("id")))).get("quantity")).intValue());
    }
    @Test void currentGrantsDatasourceDisableAndEnvironmentIsolationAreChecked() {
        var viewer=actor(control.ensurePrincipal("test","viewer-"+suffix,"Viewer"),tenant,app);
        control.addMember(admin,tenant,viewer.principalId(),TenantRole.MEMBER);
        control.grantApp(admin,tenant,app,viewer.principalId(),AppRole.VIEWER);
        assertNotNull(data.resolve(viewer,tenant,app,binding.id(),false));
        denied(ErrorCode.FORBIDDEN,()->data.resolve(viewer,tenant,app,binding.id(),true));
        control.revokeAppGrant(admin,tenant,app,viewer.principalId());
        denied(ErrorCode.NOT_FOUND,()->data.resolve(viewer,tenant,app,binding.id(),false));
        try{
            data.setActive(admin,tenant,source,false);
            denied(ErrorCode.FORBIDDEN,()->data.resolve(admin,tenant,app,binding.id(),false));
        }finally{data.setActive(admin,tenant,source,true);}
        String name="dev-"+UUID.randomUUID();write(s->s.insert("orders",values(name,1)));
        assertTrue(data.execute(admin,tenant,app,prodBinding.id(),false,s->s.select("orders",query("name",name))).isEmpty());
    }

    @Test void interruptedActivationRetriesUseExistingOwnedObjectsAndImmutableDefinitions() {
        int roles = jdbc.queryForObject("SELECT count(*) FROM pg_roles WHERE rolname LIKE ?",Integer.class,objectPrefix+"%");
        jdbc.update("UPDATE "+table("data_bindings")+" SET state='PENDING' WHERE id=?",binding.id());
        assertEquals(binding.id(),data.bind(admin,tenant,app,source,Environment.dev).id());
        var resource = data.resources(admin,tenant,app,binding.id()).stream().filter(r->r.definition().name().equals("orders")).findFirst().orElseThrow();
        jdbc.update("UPDATE "+table("data_resources")+" SET state='PENDING' WHERE id=?",resource.id());
        assertEquals(resource.id(),data.createResource(admin,tenant,app,binding.id(),definition("orders")).id());
        assertEquals(roles,jdbc.queryForObject("SELECT count(*) FROM pg_roles WHERE rolname LIKE ?",Integer.class,objectPrefix+"%"));
        denied(ErrorCode.CONFLICT,()->data.createResource(admin,tenant,app,binding.id(),new Definition("orders",List.of(new Field("name",Kind.TEXT,true,true,true,true)))));
    }
    @Test void oversizedMutationRollsBackEveryAffectedRow() throws Exception {
        try(var c=ds.getConnection();var p=c.prepareStatement("INSERT INTO "+qualified(access,"orders")+" (id,name,quantity) VALUES (?,?,777)")) {
            for(int i=0;i<101;i++){p.setObject(1,UUID.randomUUID());p.setString(2,"limit-"+suffix+"-"+i);p.addBatch();}
            p.executeBatch();
        }
        denied(ErrorCode.RESOURCE_LIMIT,()->write(s->s.update("orders",Map.of("quantity",778),List.of(new Condition("quantity",Operator.EQ,777)))));
        assertEquals(101,jdbc.queryForObject("SELECT count(*) FROM "+qualified(access,"orders")+" WHERE quantity=777 AND version=1",Integer.class));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM "+qualified(access,"orders")+" WHERE quantity=778",Integer.class));
    }
    @Test void aSelectPastTheResultSizeIsRefusedAndAPageOfTheSameRowsThatFitsIsReturned() throws Exception {
        try(var c=ds.getConnection();var p=c.prepareStatement("INSERT INTO "+qualified(access,"orders")+" (id,name,quantity) VALUES (?,?,555)")) {
            for(int i=0;i<60;i++){p.setObject(1,UUID.randomUUID());p.setString(2,"wide-"+suffix+"-"+i+"-"+"宽".repeat(600));p.addBatch();}
            p.executeBatch();
        }
        var wide=List.of(new Condition("quantity",Operator.EQ,555));
        var error=assertThrows(PlatformException.class,()->read(s->s.select("orders",new Query(wide,null,null,60,null))));
        assertEquals(ErrorCode.RESOURCE_LIMIT,error.code());
        assertEquals("result_size",error.details().get("rule"));
        assertEquals(25,read(s->s.select("orders",new Query(wide,null,null,25,null))).size());
    }
    @Test void rowsAreSharedByEveryAuthorizedDeveloperOfTheApplicationOnly() {
        data.createResource(admin,tenant,app,binding.id(),definition("shared_events"));
        String name="shared-"+UUID.randomUUID();
        write(s->s.insert("shared_events",values(name,1)));
        assertEquals(1,data.execute(bobApp,tenant,app,binding.id(),false,s->s.select("shared_events",query("name",name))).size());
        denied(ErrorCode.NOT_FOUND,()->data.resolve(actor(bob,tenant,otherApp),tenant,otherApp,otherBinding.id(),false));
    }

    private ExecutionResult run(String source,boolean readOnly){
        var identity=new ExecutionIdentity(tenant.toString(),app.toString(),"dev",UUID.randomUUID().toString());
        return new TransactionalActionRunner(pools).execute(source,JsonCodec.parse("{}"),identity,ExecutionLimits.defaults(),access,readOnly,ignored->{});
    }
    private <T>T write(java.util.function.Function<BusinessSession,T> work){return data.execute(admin,tenant,app,binding.id(),true,work);}
    private <T>T read(java.util.function.Function<BusinessSession,T> work){return data.execute(admin,tenant,app,binding.id(),false,work);}
    private RequestActor actor(UUID principal,UUID tenant,UUID app){return new RequestActor(principal,"test",tenant,app,SCOPES);}
    private static Definition definition(String name){return new Definition(name,List.of(
            new Field("name",Kind.TEXT,true,true,true,true),new Field("quantity",Kind.INTEGER,true,true,true,false),
            new Field("price",Kind.DECIMAL,false,true,true,false),new Field("secret",Kind.TEXT,false,false,true,false),
            new Field("server_note",Kind.TEXT,false,true,false,false)));}
    private static Map<String,Object> values(String name,int quantity){return Map.of("name",name,"quantity",quantity,"price","12.34","secret","hidden");}
    private static Query query(String field,Object value){return new Query(List.of(new Condition(field,Operator.EQ,value)),null,null,null,null);}
    private String table(String name){return DataRules.quote(schema)+"."+name;}
    private static String qualified(DataAccess access,String entity){return DataRules.quote(access.schema())+"."+DataRules.quote(access.resources().get(entity).table());}
    private static void denied(ErrorCode code,Runnable work){assertEquals(code,assertThrows(PlatformException.class,work::run).code());}
}

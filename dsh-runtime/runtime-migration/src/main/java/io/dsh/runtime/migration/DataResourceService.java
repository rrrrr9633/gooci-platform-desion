package io.dsh.runtime.migration;

import io.dsh.runtime.contract.*;
import io.dsh.runtime.contract.DataModel.*;
import io.dsh.runtime.persistence.*;
import io.dsh.runtime.control.*;
import java.sql.*;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.function.Function;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Control-plane management and trusted capability resolution; never loaded into the Worker. */
public final class DataResourceService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final String prefix;
    private final ControlService control;
    private final SecretCipher cipher;
    private final DataProperties properties;
    private final ConnectionPools pools;
    private final CapacityGate gate;
    /** This runtime's shared login role name on every target database. */
    private final String executorRole;
    /** Shared login credentials per target database ({@code host:port/database}), decrypted once. */
    private final Map<String, PgCredentials> executors = new java.util.concurrent.ConcurrentHashMap<>();

    public DataResourceService(DataSource controlDb, String schema, ControlService control, SecretCipher cipher,
                               DataProperties properties, ConnectionPools pools) {
        this(controlDb, schema, control, cipher, properties, pools,
                new CapacityGate(new CapacityGate.Settings(pools.connections(), 1000, 5000)));
    }

    public DataResourceService(DataSource controlDb, String schema, ControlService control, SecretCipher cipher,
                               DataProperties properties, ConnectionPools pools, CapacityGate gate) {
        this.jdbc = new JdbcTemplate(controlDb);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(controlDb)); tx.setTimeout(20);
        this.prefix = DataRules.quote(ControlProperties.validateSchema(schema)) + ".";
        this.control = control; this.cipher = cipher; this.properties = properties; this.pools = pools;
        this.gate = Objects.requireNonNull(gate);
        this.executorRole = DataRules.executorRole(schema, properties.objectPrefix());
    }

    /** The node's database concurrency; function calls hold one of its permits for the whole call. */
    public CapacityGate gate() { return gate; }

    /**
     * A business transaction for a caller that already holds a database concurrency permit for longer than this
     * transaction (a function call holds it from before dispatch until the Worker replied).
     */
    public BusinessSession admittedSession(DataAccess access, boolean readOnly, long timeoutMillis) {
        return new BusinessSession(pools, access, readOnly, timeoutMillis, null);
    }

    /** The shared login role of this runtime (tests clean it up). */
    public String executorRole() { return executorRole; }

    /**
     * A business transaction admitted by the database concurrency: waits for a permit (at most the configured queue
     * time from {@code arrivalNanos}) and releases it when the session closes.
     */
    public BusinessSession session(DataAccess access, boolean readOnly, long timeoutMillis, long arrivalNanos) {
        var permit = gate.enter(access.tenantId(), arrivalNanos);
        return new BusinessSession(pools, access, readOnly, timeoutMillis, permit);
    }

    public record RegisterSource(String name, String host, int port, String database, String username, String password, String sslMode) {
        @Override public String toString() { return "RegisterSource[credentials=redacted]"; }
    }

    public SourceView register(RequestActor actor, UUID tenant, RegisterSource input) {
        control.authorizeTenantData(actor, tenant);
        if (input == null || input.name() == null || input.name().isBlank() || input.name().length() > 160
                || input.username() == null || input.username().length() > 128
                || input.password() == null || input.password().length() > 4096) throw DataRules.invalid("Invalid datasource");
        String mode = input.sslMode() == null ? "disable" : input.sslMode();
        endpointAllowed(input.host(), input.port(), input.database());
        var credentials = new PgCredentials(input.host(), input.port(), input.database(), input.username(), input.password(), mode);
        testCredentials(credentials);
        UUID id = UUID.randomUUID();
        return tx.execute(status -> {
            lockTenant(tenant); control.authorizeTenantData(actor, tenant);
            jdbc.update("INSERT INTO " + table("data_sources")
                    + " (id,tenant_id,name,host,port,database_name,username,ssl_mode,secret_ciphertext) VALUES (?,?,?,?,?,?,?,?,?)",
                    id, tenant, input.name(), input.host(), input.port(), input.database(), input.username(), mode,
                    cipher.encrypt(input.password(), sourceAad(tenant, id)));
            return sourceView(source(tenant, id));
        });
    }
    public List<SourceView> sources(RequestActor actor, UUID tenant) {
        control.authorizeTenantData(actor, tenant);
        return jdbc.query("SELECT * FROM " + table("data_sources") + " WHERE tenant_id = ? ORDER BY created_at,id",
                (r,n) -> sourceView(sourceRow(r)), tenant);
    }
    public Map<String,Object> test(RequestActor actor, UUID tenant, UUID id) {
        control.authorizeTenantData(actor, tenant);
        return testCredentials(admin(source(tenant, id)));
    }
    public SourceView setActive(RequestActor actor, UUID tenant, UUID id, boolean active) {
        control.authorizeTenantData(actor, tenant);
        return tx.execute(status -> {
            lockTenant(tenant); control.authorizeTenantData(actor, tenant); source(tenant,id);
            jdbc.update("UPDATE " + table("data_sources") + " SET active=? WHERE tenant_id=? AND id=?", active,tenant,id);
            return sourceView(source(tenant,id));
        });
    }
    public void rotateCredential(RequestActor actor, UUID tenant, UUID id, String password) {
        control.authorizeTenantData(actor,tenant);
        if (password == null || password.isEmpty() || password.length()>4096) throw DataRules.invalid("Invalid credential");
        tx.executeWithoutResult(status -> {
            lockTenant(tenant); control.authorizeTenantData(actor,tenant);
            Source s=source(tenant,id);
            testCredentials(new PgCredentials(s.host,s.port,s.database,s.user,password,s.ssl));
            jdbc.update("UPDATE " + table("data_sources") + " SET secret_ciphertext=? WHERE tenant_id=? AND id=?",
                    cipher.encrypt(password,sourceAad(tenant,id)),tenant,id);
        });
    }

    /**
     * Bind an application environment to a datasource: one application schema {@code <tenant>_<app>_<env>} owned by a
     * NOLOGIN owner role and used through one unprivileged LOGIN role. Names and the generated secret are reserved in
     * the control catalog before any DDL, so a failed provisioning can be retried.
     */
    public BindingView bind(RequestActor actor, UUID tenant, UUID app, UUID datasource, Environment environment) {
        if (environment == null || datasource == null) throw DataRules.invalid("Binding target required");
        control.authorizeTenantData(actor,tenant);
        control.authorizeAppData(actor,tenant,app,"schema:manage");
        UUID bindingId = tx.execute(status -> {
            lockTenant(tenant); control.authorizeTenantData(actor,tenant);
            control.authorizeAppData(actor,tenant,app,"schema:manage");
            Source src=source(tenant,datasource); active(src);
            var existing=jdbc.query("SELECT id,datasource_id FROM " + table("data_bindings")
                    + " WHERE tenant_id=? AND app_id=? AND environment=?", (r,n)->Map.entry(r.getObject(1,UUID.class),r.getObject(2,UUID.class)),tenant,app,environment.name());
            if (!existing.isEmpty()) {
                if (!existing.getFirst().getValue().equals(datasource)) throw new PlatformException(ErrorCode.CONFLICT,"Environment already bound to another datasource");
                return existing.getFirst().getKey();
            }
            var codes=jdbc.query("SELECT t.code,a.code FROM "+table("tenants")+" t JOIN "+table("apps")+" a ON a.tenant_id=t.id WHERE t.id=? AND a.id=?",
                    (r,n)->new String[]{r.getString(1),r.getString(2)},tenant,app);
            if (codes.isEmpty()) throw new PlatformException(ErrorCode.NOT_FOUND,"App not found in tenant");
            String schema=DataRules.appSchema(properties.objectPrefix(),codes.getFirst()[0],codes.getFirst()[1],environment);
            UUID id=UUID.randomUUID();
            try {
                jdbc.update("INSERT INTO " + table("data_bindings")
                        + " (id,tenant_id,app_id,datasource_id,environment,schema_name,owner_role,runtime_role,secret_ciphertext) VALUES (?,?,?,?,?,?,?,?,?)",
                        id,tenant,app,datasource,environment.name(),schema,DataRules.ownerRole(schema),DataRules.runtimeRole(schema),
                        RETIRED_SECRET);
            } catch (org.springframework.dao.DuplicateKeyException e) {
                throw new PlatformException(ErrorCode.CONFLICT,"应用 schema "+schema+" 已被其他应用使用",DataRules.detail("rule","schema_name"));
            }
            return id;
        });
        return tx.execute(status -> {
            lockTenant(tenant); control.authorizeTenantData(actor,tenant);
            control.authorizeAppData(actor,tenant,app,"schema:manage");
            Binding binding=binding(tenant,app,bindingId); Source src=source(tenant,binding.datasource); active(src);
            if (!binding.state.equals("READY")) {
                String executor=executorCredentials(src).username();
                targetTransaction(admin(src), connection -> { provision(connection,binding,executor); return null; });
                jdbc.update("UPDATE " + table("data_bindings") + " SET state='READY', executor_ready=true WHERE id=?",binding.id);
            }
            return view(binding(tenant,app,bindingId));
        });
    }
    public List<BindingView> bindings(RequestActor actor, UUID tenant, UUID app) {
        control.authorizeAppData(actor,tenant,app,"data:read");
        return jdbc.query(bindingSql() + " WHERE b.tenant_id=? AND b.app_id=? ORDER BY b.environment", this::bindingRow,tenant,app)
                .stream().map(this::view).toList();
    }

    /**
     * Create one new entity (P2 shortcut). Existing entities change only through schema plans; an identical
     * definition is idempotent. A reserved PENDING resource can be retried after an interrupted activation.
     */
    public ResourceView createResource(RequestActor actor, UUID tenant, UUID app, UUID bindingId, Definition request) {
        control.authorizeAppData(actor,tenant,app,"schema:manage");
        Definition definition=DataRules.stored(request); String json=DataJson.write(definition), hash=SchemaService.hash(definition);
        UUID resourceId=tx.execute(status -> {
            lockTenant(tenant); control.authorizeAppData(actor,tenant,app,"schema:manage");
            Binding b=binding(tenant,app,bindingId); ready(b); active(source(tenant,b.datasource));
            var existing=jdbc.query("SELECT id,definition_hash,state FROM " + table("data_resources") + " WHERE binding_id=? AND logical_name=?",
                    (r,n)->new String[]{r.getString(1),r.getString(2),r.getString(3)},bindingId,definition.name());
            if (!existing.isEmpty()) {
                if (existing.getFirst()[2].equals("DEPRECATED") || !existing.getFirst()[1].equals(hash))
                    throw new PlatformException(ErrorCode.CONFLICT,"实体 "+definition.name()+" 已存在；修改或恢复请使用 schema:plan",
                            DataRules.detail("entity",definition.name(),"rule","immutable","hint","POST .../envs/{env}/schema:plan 提交完整目标定义"));
                return UUID.fromString(existing.getFirst()[0]);
            }
            var targets=new HashMap<String,String>();
            for (var r:resourceRows(bindingId)) if (r.state.equals("READY")) targets.put(r.definition.name(),r.physical);
            for (var f:definition.fields()) if (f.type()==Kind.REF && !targets.containsKey(f.target()) && !f.target().equals(definition.name()))
                throw DataRules.invalid("字段 "+f.name()+" 引用了不存在的实体 "+f.target(),DataRules.detail("entity",definition.name(),"field",f.name(),"rule","target"));
            UUID id=UUID.randomUUID();
            String physicalTable=definition.name();
            var indexes=new ArrayList<SchemaPlanner.IndexState>();
            if (definition.indexes()!=null) for (var index:definition.indexes())
                indexes.add(new SchemaPlanner.IndexState(SchemaPlanner.name("i",id,physicalTable,index),index.fields(),Boolean.TRUE.equals(index.unique())));
            jdbc.update("INSERT INTO " + table("data_resources")
                    + " (id,tenant_id,app_id,binding_id,logical_name,physical_table,definition,definition_hash,physical) VALUES (?,?,?,?,?,?,?::jsonb,?,?::jsonb)",
                    id,tenant,app,bindingId,definition.name(),physicalTable,json,hash,DataJson.write(new Physical(indexes,List.of())));
            return id;
        });
        return tx.execute(status -> {
            lockTenant(tenant); control.authorizeAppData(actor,tenant,app,"schema:manage");
            Binding b=binding(tenant,app,bindingId); ready(b); Source src=source(tenant,b.datasource); active(src);
            Resource row=resource(bindingId,resourceId);
            if (!row.state.equals("READY")) {
                var tables=new HashMap<String,Resource>();
                for (var r:resourceRows(bindingId)) if (r.state.equals("READY") || r.id.equals(row.id)) tables.put(r.definition.name(),r);
                targetTransaction(admin(src), c -> { createTable(c,b,row,tables); return null; });
                jdbc.update("UPDATE " + table("data_resources") + " SET state='READY' WHERE id=?",row.id);
                recordVersion(b,null,actor.principalId());
            }
            Resource saved=resource(bindingId,resourceId);
            return new ResourceView(saved.id,bindingId,saved.definition,saved.state);
        });
    }

    /** Bump the binding's schema version and snapshot its active definitions. */
    int recordVersion(Binding b, UUID planId, UUID principal) {
        Integer version=jdbc.queryForObject("UPDATE "+table("data_bindings")+" SET schema_version=schema_version+1 WHERE id=? RETURNING schema_version",Integer.class,b.id);
        var active=resourceRows(b.id).stream().filter(r->r.state.equals("READY")).map(r->r.definition).toList();
        String json=DataJson.write(active);
        jdbc.update("INSERT INTO "+table("schema_versions")+" (binding_id,version,plan_id,entities,digest,applied_by) VALUES (?,?,?,?::jsonb,?,?)",
                b.id,version,planId,json,hash(json),principal);
        return version;
    }

    public List<ResourceView> resources(RequestActor actor, UUID tenant, UUID app, UUID bindingId) {
        control.authorizeAppData(actor,tenant,app,"data:read");
        Binding b=binding(tenant,app,bindingId); active(source(tenant,b.datasource));
        return resourceRows(bindingId).stream().map(r->new ResourceView(r.id,bindingId,r.definition,r.state)).toList();
    }

    /** Internal trusted capability, never an HTTP response. */
    public DataAccess resolve(RequestActor actor, UUID tenant, UUID app, UUID bindingId, boolean write) {
        control.authorizeAppData(actor,tenant,app,write ? "data:write":"data:read");
        return access(binding(tenant,app,bindingId),write);
    }

    /** Trusted capability for function invocations and dev data operations; the caller must be allowed to execute functions. */
    public DataAccess executionAccess(RequestActor actor, UUID tenant, UUID app, Environment environment) {
        control.authorizeAppAction(actor,tenant,app,"action:execute");
        return environmentAccess(tenant,app,environment);
    }

    /** Trusted capability for prod calls of a publish link; only the DSH service identity is accepted. */
    public DataAccess publishAccess(RequestActor actor, UUID tenant, UUID app) {
        control.authorizePublishCall(actor,tenant,app);
        return environmentAccess(tenant,app,Environment.prod);
    }

    /**
     * {@link #access} of an environment's binding with the binding, its datasource and READY resources read in one round
     * trip; same checks in the same order.
     */
    private DataAccess environmentAccess(UUID tenant, UUID app, Environment environment) {
        String sql = "SELECT b.*, s.id AS s_id, s.tenant_id AS s_tenant_id, s.name AS s_name, s.host AS s_host, s.port AS s_port,"
                + " s.database_name AS s_database_name, s.username AS s_username, s.ssl_mode AS s_ssl_mode,"
                + " s.secret_ciphertext AS s_secret_ciphertext, s.active AS s_active, s.created_at AS s_created_at,"
                + " r.id AS r_id, r.physical_table AS r_physical_table, r.definition AS r_definition FROM " + table("data_bindings") + " b"
                + " LEFT JOIN " + table("data_sources") + " s ON s.tenant_id = b.tenant_id AND s.id = b.datasource_id"
                + " LEFT JOIN " + table("data_resources") + " r ON r.binding_id = b.id AND r.state = 'READY'"
                + " WHERE b.tenant_id=? AND b.app_id=? AND b.environment=? ORDER BY b.id, r.logical_name";
        record Row(Binding binding, Source source, Map<String,DataAccess.Resource> resources) {}
        var row = jdbc.query(sql, (org.springframework.jdbc.core.ResultSetExtractor<Row>) rs -> {
            if (!rs.next()) throw new PlatformException(ErrorCode.CONFLICT,"应用在 "+environment.name()+" 环境还没有数据绑定",
                    DataRules.detail("rule","no_binding","hint","先为应用绑定数据源：POST /v1/tenants/{tenantId}/apps/{appId}/bindings"));
            Binding b = bindingRow(rs, 0);
            ready(b);
            if (rs.getObject("s_id", UUID.class) == null) throw new PlatformException(ErrorCode.NOT_FOUND,"Datasource not found");
            var src = new Source(rs.getObject("s_id",UUID.class),rs.getObject("s_tenant_id",UUID.class),rs.getString("s_name"),rs.getString("s_host"),
                    rs.getInt("s_port"),rs.getString("s_database_name"),rs.getString("s_username"),rs.getString("s_ssl_mode"),
                    rs.getString("s_secret_ciphertext"),rs.getBoolean("s_active"),rs.getTimestamp("s_created_at").toInstant());
            active(src);
            endpointAllowed(src.host,src.port,src.database);
            var resources=new LinkedHashMap<String,DataAccess.Resource>();
            do {
                if (!b.id.equals(rs.getObject("id",UUID.class))) break;
                UUID resource = rs.getObject("r_id",UUID.class);
                if (resource != null) {
                    var definition = DataJson.read(rs.getString("r_definition"),Definition.class);
                    resources.put(definition.name(),new DataAccess.Resource(resource,rs.getString("r_physical_table"),definition));
                }
            } while (rs.next());
            return new Row(b, src, resources);
        }, tenant, app, environment.name());
        var b = row.binding();
        return new DataAccess(b.id,b.tenant,b.app,b.environment,b.schema,b.role,executorFor(b,row.source()),row.resources(),true);
    }

    private DataAccess access(Binding b, boolean write) {
        ready(b); Source s=source(b.tenant,b.datasource); active(s);
        endpointAllowed(s.host,s.port,s.database);
        var resources=new LinkedHashMap<String,DataAccess.Resource>();
        for (var r:resourceRows(b.id)) if (r.state.equals("READY")) resources.put(r.definition.name(),new DataAccess.Resource(r.id,r.physical,r.definition));
        return new DataAccess(b.id,b.tenant,b.app,b.environment,b.schema,b.role,executorFor(b,s),resources,write);
    }

    /**
     * The shared login credentials for a READY binding's target. A binding created before the shared login role (M5)
     * is converted once: its runtime role is granted to the login role (SET only, no inheritance) and made NOLOGIN.
     */
    private PgCredentials executorFor(Binding b, Source src) {
        var executor = executorCredentials(src);
        if (!b.executorReady) tx.executeWithoutResult(status -> {
            Boolean converted = jdbc.queryForObject("SELECT executor_ready FROM " + table("data_bindings") + " WHERE id=? FOR UPDATE", Boolean.class, b.id);
            if (Boolean.TRUE.equals(converted)) return;
            targetTransaction(admin(src), c -> {
                if (!exists(c, "SELECT EXISTS(SELECT 1 FROM pg_roles WHERE rolname=?)", b.role))
                    throw new PlatformException(ErrorCode.CONFLICT, "应用运行角色不存在", DataRules.detail("rule", "runtime_role"));
                grantExecutor(c, b.role, executor.username());
                sql(c, "ALTER ROLE " + DataRules.quote(b.role) + " NOLOGIN");
                return null;
            });
            jdbc.update("UPDATE " + table("data_bindings") + " SET executor_ready=true, secret_ciphertext=? WHERE id=?", RETIRED_SECRET, b.id);
        });
        return executor;
    }

    /**
     * This runtime's shared login role on the source's database, created through the source's administrative account
     * on first use. The name and a generated password are reserved in the control catalog before any DDL, so an
     * interrupted creation can be retried; a role of that name that this runtime did not reserve is never adopted.
     */
    private PgCredentials executorCredentials(Source src) {
        String target = src.host + ":" + src.port + "/" + src.database;
        var cached = executors.get(target);
        if (cached != null) return cached;
        String aad = "executor:" + target + ":" + executorRole;
        var credentials = tx.execute(status -> {
            boolean reserved = jdbc.update("INSERT INTO " + table("data_executors") + " (host,port,database_name,role_name,secret_ciphertext)"
                    + " VALUES (?,?,?,?,?) ON CONFLICT DO NOTHING", src.host, src.port, src.database, executorRole, cipher.encrypt(password(), aad)) == 1;
            var row = jdbc.queryForMap("SELECT role_name, secret_ciphertext, state FROM " + table("data_executors")
                    + " WHERE host=? AND port=? AND database_name=? FOR UPDATE", src.host, src.port, src.database);
            if (!executorRole.equals(row.get("role_name"))) throw new PlatformException(ErrorCode.CONFLICT, "共享登录角色名称与运行时配置不一致");
            String secret = cipher.decrypt((String) row.get("secret_ciphertext"), aad);
            if (!secret.matches("[a-f0-9]{64}")) throw new IllegalStateException("Invalid generated credential");
            if (!"READY".equals(row.get("state"))) {
                targetTransaction(admin(src), c -> {
                    boolean exists = exists(c, "SELECT EXISTS(SELECT 1 FROM pg_roles WHERE rolname=?)", executorRole);
                    if (exists && reserved) throw new PlatformException(ErrorCode.CONFLICT, "数据库中已存在同名角色 " + executorRole + "，不是本运行时创建的",
                            DataRules.detail("rule", "role_name"));
                    // Only server-generated hex passwords are embedded; never user input.
                    sql(c, (exists ? "ALTER ROLE " : "CREATE ROLE ") + DataRules.quote(executorRole) + " WITH LOGIN PASSWORD '" + secret + "'"
                            + " NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS NOREPLICATION");
                    return null;
                });
                jdbc.update("UPDATE " + table("data_executors") + " SET state='READY' WHERE host=? AND port=? AND database_name=?", src.host, src.port, src.database);
            }
            return new PgCredentials(src.host, src.port, src.database, executorRole, secret, src.ssl);
        });
        var previous = executors.putIfAbsent(target, credentials);
        return previous == null ? credentials : previous;
    }

    /** Membership that only allows {@code SET ROLE} (PostgreSQL 16+); before 16 the NOINHERIT login role inherits nothing anyway. */
    private static void grantExecutor(Connection c, String role, String executor) throws SQLException {
        int version;
        try (var s = c.createStatement(); var r = s.executeQuery("SELECT current_setting('server_version_num')::int")) { r.next(); version = r.getInt(1); }
        sql(c, "GRANT " + DataRules.quote(role) + " TO " + DataRules.quote(executor) + (version >= 160000 ? " WITH INHERIT FALSE, SET TRUE" : ""));
    }

    Binding environmentBinding(UUID tenant, UUID app, Environment environment) {
        var rows=jdbc.query(bindingSql()+" WHERE b.tenant_id=? AND b.app_id=? AND b.environment=?",this::bindingRow,tenant,app,environment.name());
        if (rows.isEmpty()) throw new PlatformException(ErrorCode.CONFLICT,"应用在 "+environment.name()+" 环境还没有数据绑定",
                DataRules.detail("rule","no_binding","hint","先为应用绑定数据源：POST /v1/tenants/{tenantId}/apps/{appId}/bindings"));
        return rows.getFirst();
    }

    /** Owner-role transaction against the binding's datasource, for migrations and data checks. */
    <T> T ownerTransaction(UUID tenant, Binding b, SqlFunction<T> work) { return ownerTransaction(tenant,b,5,work); }

    <T> T ownerTransaction(UUID tenant, Binding b, int timeoutSeconds, SqlFunction<T> work) {
        Source src=source(tenant,b.datasource); active(src);
        return targetTransaction(admin(src), timeoutSeconds, c -> {
            sql(c,"SET LOCAL ROLE " + DataRules.quote(b.owner));
            T result=work.run(c);
            sql(c,"RESET ROLE");
            return result;
        });
    }

    ConnectionPools pools() { return pools; }

    /** HTTP CRUD and SDK share the same JDBC transaction implementation. */
    public <T> T execute(RequestActor actor, UUID tenant, UUID app, UUID bindingId, boolean write, Function<BusinessSession,T> work) {
        long arrival=System.nanoTime();
        DataAccess access=resolve(actor,tenant,app,bindingId,write);
        try (var session=session(access,!write,5000,arrival)) {
            T result=work.apply(session);
            // Reject known revocations before commit; already-running commits are in-flight operations.
            resolve(actor,tenant,app,bindingId,write);
            session.commit(result);
            return result;
        }
    }

    /**
     * Create the application schema, its owner role and its runtime role, or verify an earlier attempt. The
     * {@code _dsh_app} marker ties the schema to exactly one binding; an unrelated schema or role with the same name
     * is never adopted.
     */
    private void provision(Connection c, Binding b, String executor) throws SQLException {
        String schema=DataRules.quote(b.schema),owner=DataRules.quote(b.owner),role=DataRules.quote(b.role);
        if (!exists(c,"SELECT EXISTS(SELECT 1 FROM pg_namespace WHERE nspname=?)",b.schema)) {
            if (exists(c,"SELECT EXISTS(SELECT 1 FROM pg_roles WHERE rolname=?)",b.owner) || exists(c,"SELECT EXISTS(SELECT 1 FROM pg_roles WHERE rolname=?)",b.role))
                throw new PlatformException(ErrorCode.CONFLICT,"数据库中已存在应用 "+b.schema+" 的同名角色",DataRules.detail("rule","role_name"));
            sql(c,"CREATE ROLE " + owner + " NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS");
            sql(c,"CREATE SCHEMA " + schema + " AUTHORIZATION " + owner);
            sql(c,"REVOKE ALL ON SCHEMA " + schema + " FROM PUBLIC");
            sql(c,"SET LOCAL ROLE " + owner);
            sql(c,"CREATE TABLE " + schema + "._dsh_app (binding_id uuid PRIMARY KEY, app_id uuid NOT NULL, environment text NOT NULL, runtime_role text NOT NULL)");
            try(var p=c.prepareStatement("INSERT INTO " + schema + "._dsh_app VALUES (?,?,?,?)")){
                p.setObject(1,b.id);p.setObject(2,b.app);p.setString(3,b.environment.name());p.setString(4,b.role);p.executeUpdate();
            }
            sql(c,"CREATE TABLE " + schema + "._dsh_resources (id uuid PRIMARY KEY, definition_hash text NOT NULL)");
            sql(c,"RESET ROLE");
        } else {
            try(var p=c.prepareStatement("SELECT n.nspowner=r.oid FROM pg_namespace n JOIN pg_roles r ON r.rolname=? WHERE n.nspname=?")){
                p.setString(1,b.owner);p.setString(2,b.schema);try(var rs=p.executeQuery()){
                    if(!rs.next()||!rs.getBoolean(1))throw new PlatformException(ErrorCode.CONFLICT,"数据库中已存在同名 schema "+b.schema,DataRules.detail("rule","schema_name"));
                }
            }
            try(var p=c.prepareStatement("SELECT binding_id FROM " + schema + "._dsh_app");var r=p.executeQuery()){
                if(!r.next()||!b.id.equals(r.getObject(1,UUID.class))||r.next())throw new PlatformException(ErrorCode.CONFLICT,"schema "+b.schema+" 属于其他绑定",DataRules.detail("rule","schema_name"));
            }
        }
        // The runtime role cannot log in: the trusted runtime switches to it from the shared login role per transaction.
        if (!exists(c,"SELECT EXISTS(SELECT 1 FROM pg_roles WHERE rolname=?)",b.role))
            sql(c,"CREATE ROLE " + role + " NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOBYPASSRLS");
        sql(c,"GRANT USAGE ON SCHEMA " + schema + " TO " + role);
        grantExecutor(c,b.role,executor);
        sql(c,"ALTER ROLE " + role + " NOLOGIN");
    }
    private static boolean exists(Connection c,String sql,String value)throws SQLException{
        try(var p=c.prepareStatement(sql)){p.setString(1,value);try(var r=p.executeQuery()){r.next();return r.getBoolean(1);}}
    }

    /** Only recorded, generated application namespaces may be dropped. Never use DROP OWNED, which
     * could remove unrelated objects outside the application's schema. DDL and roles commit together. */
    void deleteAppBindings(UUID tenant, UUID app) {
        var codes = jdbc.queryForObject("SELECT t.code,a.code FROM " + table("tenants") + " t JOIN " + table("apps")
                + " a ON a.tenant_id=t.id WHERE t.id=? AND a.id=?", (r,n) -> new String[]{r.getString(1), r.getString(2)}, tenant, app);
        var bindings = jdbc.query(bindingSql() + " WHERE b.tenant_id=? AND b.app_id=? ORDER BY b.environment", this::bindingRow, tenant, app);
        for (Binding b : bindings) {
            String expected = DataRules.appSchema(properties.objectPrefix(), codes[0], codes[1], b.environment);
            if (!expected.equals(b.schema) || !DataRules.ownerRole(expected).equals(b.owner) || !DataRules.runtimeRole(expected).equals(b.role))
                throw new PlatformException(ErrorCode.CONFLICT, "应用数据库绑定与生成的 schema 名称不一致，无法删除");
            targetTransaction(admin(source(tenant, b.datasource)), 30, c -> {
                if (exists(c, "SELECT EXISTS(SELECT 1 FROM pg_namespace WHERE nspname=?)", b.schema)) {
                    try (var p = c.prepareStatement("SELECT pg_get_userbyid(nspowner) FROM pg_namespace WHERE nspname=?")) {
                        p.setString(1, b.schema);
                        try (var r = p.executeQuery()) {
                            if (!r.next() || !b.owner.equals(r.getString(1)))
                                throw new PlatformException(ErrorCode.CONFLICT, "应用 schema 所有者不匹配，无法删除");
                        }
                    }
                    try (var p = c.prepareStatement("SELECT binding_id,app_id,environment,runtime_role FROM " + DataRules.quote(b.schema) + "._dsh_app"); var r = p.executeQuery()) {
                        if (!r.next() || !b.id.equals(r.getObject(1, UUID.class)) || !b.app.equals(r.getObject(2, UUID.class))
                                || !b.environment.name().equals(r.getString(3)) || !b.role.equals(r.getString(4)) || r.next())
                            throw new PlatformException(ErrorCode.CONFLICT, "应用 schema 归属不匹配，无法删除");
                    }
                    sql(c, "DROP SCHEMA " + DataRules.quote(b.schema) + " CASCADE");
                } else if (b.state.equals("PENDING") && (exists(c, "SELECT EXISTS(SELECT 1 FROM pg_roles WHERE rolname=?)", b.owner)
                        || exists(c, "SELECT EXISTS(SELECT 1 FROM pg_roles WHERE rolname=?)", b.role))) {
                    // Provisioning can fail because an unrelated role already has this name. Without
                    // a schema marker or a completed binding, its ownership has never been established.
                    throw new PlatformException(ErrorCode.CONFLICT, "初始化未完成且存在未确认归属的同名数据库角色，无法删除");
                }
                sql(c, "DROP ROLE IF EXISTS " + DataRules.quote(b.role));
                sql(c, "DROP ROLE IF EXISTS " + DataRules.quote(b.owner));
                return null;
            });
        }
    }

    private void createTable(Connection c, Binding b, Resource r, Map<String,Resource> tables) throws SQLException {
        String schema=DataRules.quote(b.schema);
        sql(c,"SET LOCAL ROLE " + DataRules.quote(b.owner));
        try(var p=c.prepareStatement("SELECT definition_hash FROM " + schema + "._dsh_resources WHERE id=?")){
            p.setObject(1,r.id);try(var result=p.executeQuery()){if(result.next()){
                if(!r.hash.equals(result.getString(1)))throw new SQLException("Resource definition mismatch");
                return;
            }}
        }
        var ctx=new SchemaDdl.Context(c,b.schema,b.role,r.id,b.id,0);
        var refs=new HashMap<String,SchemaDdl.Table>();
        tables.forEach((name,t)->refs.put(name,new SchemaDdl.Table(t.id,t.physical)));
        SchemaDdl.createTable(ctx,r.id,r.physical,r.definition);
        for(var f:r.definition.fields()) if(f.type()==Kind.REF) SchemaDdl.foreignKey(ctx,new SchemaDdl.Table(r.id,r.physical),f,refs);
        for(var index:r.physicalState().indexes()) SchemaDdl.sql(ctx,"CREATE "+(index.unique()?"UNIQUE ":"")+"INDEX "+DataRules.quote(index.name())+" ON "
                +schema+"."+DataRules.quote(r.physical)+" ("+quoted(index.fields())+")");
        SchemaDdl.grants(ctx,new SchemaPlanner.EntityState(r.id,r.physical,r.definition,false,null,r.physicalState().indexes(),List.of()));
        try(var p=c.prepareStatement("INSERT INTO "+schema+"._dsh_resources VALUES (?,?)")){p.setObject(1,r.id);p.setString(2,r.hash);p.executeUpdate();}
    }

    private <T>T targetTransaction(PgCredentials credentials, SqlFunction<T> work) { return targetTransaction(credentials,5,work); }

    private <T>T targetTransaction(PgCredentials credentials, int timeoutSeconds, SqlFunction<T> work) {
        if (timeoutSeconds<1 || timeoutSeconds>60) throw new IllegalArgumentException("Invalid DDL timeout");
        try(var c=credentials.connect()){
            c.setAutoCommit(false);
            try{
                sql(c,"SET LOCAL search_path = pg_catalog");sql(c,"SET LOCAL statement_timeout = '"+timeoutSeconds+"s'");sql(c,"SET LOCAL lock_timeout = '1s'");
                T result=work.run(c);c.commit();return result;
            }catch(Exception e){try{c.rollback();}catch(SQLException ignored){}throw e;}
        }catch(PlatformException e){throw e;
        }catch(Exception e){throw new PlatformException(ErrorCode.CONFLICT,"Provisioning incomplete; reserved operation can be retried");}
    }
    private Map<String,Object> testCredentials(PgCredentials credentials) {
        try(var c=credentials.connect();var p=c.prepareStatement("SELECT current_database(), current_user, current_setting('server_version'),"
                +" has_database_privilege(current_database(),'CREATE'), rolsuper OR rolcreaterole FROM pg_roles WHERE rolname=current_user");
            var r=p.executeQuery()){
            if(!r.next())throw new SQLException();
            return Map.of("connected",true,"database",r.getString(1),"username",r.getString(2),"serverVersion",r.getString(3),
                    "canCreateSchema",r.getBoolean(4),"canCreateRole",r.getBoolean(5));
        }catch(SQLException e){throw new PlatformException(ErrorCode.VALIDATION_ERROR,"Datasource connection check failed");}
    }
    private void endpointAllowed(String host,int port,String database) {
        if(!properties.allowedTargets().contains(host+":"+port+"/"+database))throw new PlatformException(ErrorCode.FORBIDDEN,"Datasource target is not allowlisted");
    }
    private PgCredentials admin(Source s) {
        endpointAllowed(s.host,s.port,s.database);
        return new PgCredentials(s.host,s.port,s.database,s.user,cipher.decrypt(s.secret,sourceAad(s.tenant,s.id)),s.ssl);
    }
    private Source source(UUID tenant,UUID id){
        var rows=jdbc.query("SELECT * FROM "+table("data_sources")+" WHERE tenant_id=? AND id=?", (r,n)->sourceRow(r),tenant,id);
        if(rows.isEmpty())throw new PlatformException(ErrorCode.NOT_FOUND,"Datasource not found");return rows.getFirst();
    }
    private Source sourceRow(ResultSet r)throws SQLException{
        return new Source(r.getObject("id",UUID.class),r.getObject("tenant_id",UUID.class),r.getString("name"),r.getString("host"),
                r.getInt("port"),r.getString("database_name"),r.getString("username"),r.getString("ssl_mode"),r.getString("secret_ciphertext"),
                r.getBoolean("active"),r.getTimestamp("created_at").toInstant());
    }
    private SourceView sourceView(Source s){return new SourceView(s.id,s.tenant,s.name,s.host,s.port,s.database,s.user,s.ssl,s.active,s.created);}
    private Binding binding(UUID tenant,UUID app,UUID id){
        var rows=jdbc.query(bindingSql()+" WHERE b.tenant_id=? AND b.app_id=? AND b.id=?",this::bindingRow,tenant,app,id);
        if(rows.isEmpty())throw new PlatformException(ErrorCode.NOT_FOUND,"Binding not found");return rows.getFirst();
    }
    private String bindingSql(){return "SELECT b.* FROM "+table("data_bindings")+" b";}
    private Binding bindingRow(ResultSet r,int n)throws SQLException{
        return new Binding(r.getObject("id",UUID.class),r.getObject("tenant_id",UUID.class),r.getObject("app_id",UUID.class),
                r.getObject("datasource_id",UUID.class),Environment.valueOf(r.getString("environment")),
                r.getString("schema_name"),r.getString("owner_role"),r.getString("runtime_role"),r.getString("secret_ciphertext"),r.getString("state"),
                r.getInt("schema_version"),r.getBoolean("executor_ready"));
    }
    private BindingView view(Binding b){return new BindingView(b.id,b.tenant,b.app,b.datasource,b.environment,b.schema,b.role,b.state);}
    private List<Resource> resourceRows(UUID binding){return jdbc.query("SELECT * FROM "+table("data_resources")+" WHERE binding_id=? ORDER BY logical_name",this::resourceRow,binding);}
    private Resource resource(UUID binding,UUID id){
        var rows=jdbc.query("SELECT * FROM "+table("data_resources")+" WHERE binding_id=? AND id=?",this::resourceRow,binding,id);
        if(rows.isEmpty())throw new PlatformException(ErrorCode.NOT_FOUND,"Resource not found");return rows.getFirst();
    }
    private Resource resourceRow(ResultSet r,int n)throws SQLException{
        int since=r.getInt("deprecated_since");
        return new Resource(r.getObject("id",UUID.class),r.getString("physical_table"),
                DataJson.read(r.getString("definition"),Definition.class),r.getString("definition_hash"),r.getString("state"),
                DataJson.read(r.getString("physical"),Physical.class),r.wasNull()?null:since);
    }
    private void lockTenant(UUID tenant){jdbc.queryForObject("SELECT id FROM "+table("tenants")+" WHERE id=? FOR UPDATE",UUID.class,tenant);}
    private void active(Source s){if(!s.active)throw new PlatformException(ErrorCode.FORBIDDEN,"Datasource disabled");}
    private void ready(Binding b){if(!b.state.equals("READY"))throw new PlatformException(ErrorCode.CONFLICT,"Binding not ready");}
    private String table(String name){return prefix+name;}
    private static String sourceAad(UUID tenant,UUID id){return "source:"+tenant+":"+id;}
    /** Bindings no longer have a password of their own (M5): the runtime role is NOLOGIN. */
    private static final String RETIRED_SECRET="retired";
    private static String quoted(List<String> fields){return fields.stream().map(DataRules::quote).collect(java.util.stream.Collectors.joining(","));}
    private static String password(){byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);return HexFormat.of().formatHex(bytes);}
    private static String hash(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException();}}
    static void sql(Connection c,String sql)throws SQLException{try(var s=c.createStatement()){s.execute(sql);}}
    private record Source(UUID id,UUID tenant,String name,String host,int port,String database,String user,String ssl,String secret,boolean active,java.time.Instant created){}
    record Binding(UUID id,UUID tenant,UUID app,UUID datasource,Environment environment,String schema,String owner,String role,String secret,String state,
                   int schemaVersion,boolean executorReady){}
    record Resource(UUID id,String physical,Definition definition,String hash,String state,Physical physicalState,Integer deprecatedSince){}
    /** Catalog of generated physical objects and deprecated fields of one entity. */
    record Physical(List<SchemaPlanner.IndexState> indexes, List<SchemaPlanner.DeprecatedFieldState> deprecatedFields){
        Physical { indexes=indexes==null?List.of():List.copyOf(indexes); deprecatedFields=deprecatedFields==null?List.of():List.copyOf(deprecatedFields); }
    }

    // ---- package access for SchemaService (same trust boundary) ----
    Binding bindingFor(UUID tenant, UUID app, Environment environment) { Binding b=environmentBinding(tenant,app,environment); ready(b); return b; }
    Binding reload(Binding b) { return binding(b.tenant,b.app,b.id); }
    List<Resource> resourcesOf(UUID bindingId) { return resourceRows(bindingId); }
    void lock(UUID tenant) { lockTenant(tenant); }
    JdbcTemplate controlJdbc() { return jdbc; }
    TransactionTemplate controlTx() { return tx; }
    String controlTable(String name) { return table(name); }
    @FunctionalInterface interface SqlFunction<T>{T run(Connection c)throws Exception;}
}

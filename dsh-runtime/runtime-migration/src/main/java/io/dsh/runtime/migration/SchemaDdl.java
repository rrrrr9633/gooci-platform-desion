package io.dsh.runtime.migration;

import io.dsh.runtime.contract.*;
import io.dsh.runtime.contract.DataModel.*;
import io.dsh.runtime.migration.SchemaPlanner.*;
import io.dsh.runtime.persistence.DataRules;
import java.sql.*;
import java.util.*;
import java.util.stream.Collectors;
import static io.dsh.runtime.persistence.DataRules.detail;

/**
 * Executes planned operations inside one target transaction as the application schema's owner role. PostgreSQL DDL
 * is transactional, so a failing step leaves the schema unchanged. Identifiers are validated logical or generated
 * names; ENUM option values match {@code [A-Za-z0-9_-]} and are the only literals embedded in DDL. Single-column
 * constraint and REF index names derive from the entity's resource id, so they stay valid when its table is renamed.
 */
final class SchemaDdl {
    /** {@code role}: the application's runtime role, which receives column privileges. */
    record Context(Connection connection, String schema, String role, UUID planId, UUID bindingId, int version) {}
    /** An entity's resource id and current table name. */
    record Table(UUID id, String name) {}

    private SchemaDdl() {}

    static void apply(Context ctx, Result result) throws SQLException {
        var tables = new HashMap<String, Table>();
        for (var e : result.entities()) tables.put(e.definition().name(), new Table(e.id(), e.table()));
        Op step = null;
        try {
            renameTables(ctx, result.ops());
            for (var op : result.ops()) {
                step = op;
                switch (op) {
                    case RenameField r -> renameColumn(ctx, tables.get(r.entity()), r.from(), r.to());
                    case WidenType w -> widen(ctx, tables.get(w.entity()), w);
                    case EnumOptions o -> enumCheck(ctx, tables.get(o.entity()), o.field());
                    case SetRequired s when !s.required() -> sql(ctx, "ALTER TABLE " + table(ctx, tables.get(s.entity())) + " ALTER COLUMN " + q(s.field()) + " DROP NOT NULL");
                    case DeprecateField d -> sql(ctx, "ALTER TABLE " + table(ctx, tables.get(d.entity())) + " ALTER COLUMN " + q(d.field().name()) + " DROP NOT NULL");
                    case DropIndex d -> sql(ctx, "DROP INDEX " + q(ctx.schema()) + "." + q(d.index().name()));
                    case SetUnique s when !s.unique() -> dropConstraints(ctx, tables.get(s.entity()), s.field(), 'u', null);
                    default -> { }
                }
            }
            for (var op : result.ops()) {
                step = op;
                if (op instanceof CreateEntity c) createTable(ctx, c.id(), c.table(), c.definition());
                if (op instanceof AddField a) addColumn(ctx, tables.get(a.entity()), a.field());
            }
            for (var op : result.ops()) {
                step = op;
                if (op instanceof CreateEntity c) for (var f : c.definition().fields()) if (f.type() == Kind.REF) foreignKey(ctx, new Table(c.id(), c.table()), f, tables);
                if (op instanceof AddField a && a.field().type() == Kind.REF) foreignKey(ctx, tables.get(a.entity()), a.field(), tables);
            }
            for (var op : result.ops()) {
                step = op;
                switch (op) {
                    case SetRequired s when s.required() -> sql(ctx, "ALTER TABLE " + table(ctx, tables.get(s.entity())) + " ALTER COLUMN " + q(s.field()) + " SET NOT NULL");
                    case SetUnique s when s.unique() -> {
                        var t = tables.get(s.entity());
                        sql(ctx, "ALTER TABLE " + table(ctx, t) + " ADD CONSTRAINT " + q(DataRules.constraintName("u", t.id(), s.field())) + " UNIQUE (" + q(s.field()) + ")");
                    }
                    case AddIndex a -> sql(ctx, "CREATE " + (a.index().unique() ? "UNIQUE " : "") + "INDEX " + q(a.index().name()) + " ON "
                            + table(ctx, tables.get(a.entity())) + " (" + a.index().fields().stream().map(SchemaDdl::q).collect(Collectors.joining(", ")) + ")");
                    default -> { }
                }
            }
            for (var op : result.ops()) {
                step = op;
                if (op instanceof PurgeField p) sql(ctx, "ALTER TABLE " + table(ctx, tables.get(p.entity())) + " DROP COLUMN " + q(p.field()));
                if (op instanceof PurgeEntity p) {
                    sql(ctx, "DROP TABLE " + q(ctx.schema()) + "." + q(p.table()));
                    try (var s = ctx.connection().prepareStatement("DELETE FROM " + q(ctx.schema()) + "._dsh_resources WHERE id = ?")) { s.setObject(1, p.id()); s.executeUpdate(); }
                }
            }
            step = null;
            for (var e : result.entities()) grants(ctx, e);
            markers(ctx, result);
        } catch (SQLException e) {
            throw failed(step, e);
        }
    }

    /** Entity renames rename their tables. Two phases through temporary names allow swapping names within one plan. */
    private static void renameTables(Context ctx, List<Op> ops) throws SQLException {
        var renames = ops.stream().filter(RenameEntity.class::isInstance).map(RenameEntity.class::cast).toList();
        for (var r : renames) sql(ctx, "ALTER TABLE " + q(ctx.schema()) + "." + q(r.fromTable()) + " RENAME TO " + q(temporary(r.id())));
        for (var r : renames) sql(ctx, "ALTER TABLE " + q(ctx.schema()) + "." + q(temporary(r.id())) + " RENAME TO " + q(r.to()));
    }
    private static String temporary(UUID id) { return "dsh_tmp_" + id.toString().replace("-", "").substring(0, 24); }

    /** Create one entity table with constraints. Foreign keys and grants are separate. */
    static void createTable(Context ctx, UUID id, String table, Definition d) throws SQLException {
        var t = new Table(id, table);
        var columns = new ArrayList<String>(List.of("id uuid PRIMARY KEY", "version bigint NOT NULL DEFAULT 1",
                "created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP", "updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP"));
        for (var f : d.fields()) columns.add(q(f.name()) + " " + DataRules.columnType(f.type()) + (f.required() ? " NOT NULL" : ""));
        sql(ctx, "CREATE TABLE " + table(ctx, t) + " (" + String.join(", ", columns) + ")");
        for (var f : d.fields()) {
            if (f.type() == Kind.ENUM) enumCheck(ctx, t, f);
            if (f.unique()) sql(ctx, "ALTER TABLE " + table(ctx, t) + " ADD CONSTRAINT " + q(DataRules.constraintName("u", id, f.name())) + " UNIQUE (" + q(f.name()) + ")");
        }
        sql(ctx, "REVOKE ALL ON TABLE " + table(ctx, t) + " FROM PUBLIC");
    }

    static void foreignKey(Context ctx, Table owner, Field f, Map<String, Table> tables) throws SQLException {
        var target = tables.get(f.target());
        if (target == null) throw new SQLException("REF target unavailable");
        sql(ctx, "ALTER TABLE " + table(ctx, owner) + " ADD CONSTRAINT " + q(DataRules.constraintName("f", owner.id(), f.name())) + " FOREIGN KEY (" + q(f.name())
                + ") REFERENCES " + table(ctx, target) + " (id) ON DELETE RESTRICT");
        sql(ctx, "CREATE INDEX " + q(DataRules.constraintName("x", owner.id(), f.name())) + " ON " + table(ctx, owner) + " (" + q(f.name()) + ")");
    }

    /** Column privileges for the application's runtime role; deprecated entities and fields get none. */
    static void grants(Context ctx, EntityState e) throws SQLException {
        String t = q(ctx.schema()) + "." + q(e.table());
        sql(ctx, "REVOKE ALL ON TABLE " + t + " FROM " + q(ctx.role()));
        if (e.deprecated()) return;
        var readable = new ArrayList<String>(DataRules.SYSTEM_COLUMNS);
        var insertable = new ArrayList<String>(List.of("id"));
        var updatable = new ArrayList<String>(List.of("version", "updated_at"));
        for (var f : e.definition().fields()) {
            if (f.readable()) readable.add(f.name());
            if (f.writable()) { insertable.add(f.name()); updatable.add(f.name()); }
        }
        sql(ctx, "GRANT SELECT (" + list(readable) + "), INSERT (" + list(insertable) + "), UPDATE (" + list(updatable) + ") ON " + t + " TO " + q(ctx.role()));
        sql(ctx, "GRANT DELETE ON " + t + " TO " + q(ctx.role()));
    }

    private static void markers(Context ctx, Result result) throws SQLException {
        String schema = q(ctx.schema());
        for (var e : result.entities()) try (var s = ctx.connection().prepareStatement("INSERT INTO " + schema
                + "._dsh_resources (id, definition_hash) VALUES (?, ?) ON CONFLICT (id) DO UPDATE SET definition_hash = EXCLUDED.definition_hash")) {
            s.setObject(1, e.id()); s.setString(2, SchemaService.hash(e.definition())); s.executeUpdate();
        }
        ensureMarkerTable(ctx);
        try (var s = ctx.connection().prepareStatement("INSERT INTO " + schema + "._dsh_schema (plan_id, binding_id, version) VALUES (?, ?, ?)")) {
            s.setObject(1, ctx.planId()); s.setObject(2, ctx.bindingId()); s.setInt(3, ctx.version()); s.executeUpdate();
        }
    }

    static void ensureMarkerTable(Context ctx) throws SQLException {
        String table = q(ctx.schema()) + "._dsh_schema";
        sql(ctx, "CREATE TABLE IF NOT EXISTS " + table + " (plan_id uuid PRIMARY KEY, binding_id uuid NOT NULL, version integer NOT NULL,"
                + " applied_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP)");
        sql(ctx, "REVOKE ALL ON TABLE " + table + " FROM PUBLIC");
    }

    /** True when the target already committed this plan (control catalog update was interrupted). */
    static boolean alreadyApplied(Context ctx) throws SQLException {
        ensureMarkerTable(ctx);
        try (var s = ctx.connection().prepareStatement("SELECT 1 FROM " + q(ctx.schema()) + "._dsh_schema WHERE plan_id = ?")) {
            s.setObject(1, ctx.planId());
            try (var r = s.executeQuery()) { return r.next(); }
        }
    }

    /** Rename a column and the per-column objects named after it, so diagnostics keep mapping to the field. */
    private static void renameColumn(Context ctx, Table t, String from, String to) throws SQLException {
        sql(ctx, "ALTER TABLE " + table(ctx, t) + " RENAME COLUMN " + q(from) + " TO " + q(to));
        for (String kind : List.of("u", "f", "e")) {
            String old = DataRules.constraintName(kind, t.id(), from);
            if (constraintExists(ctx, t, old)) sql(ctx, "ALTER TABLE " + table(ctx, t) + " RENAME CONSTRAINT " + q(old) + " TO " + q(DataRules.constraintName(kind, t.id(), to)));
        }
        String index = DataRules.constraintName("x", t.id(), from);
        try (var s = ctx.connection().prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
            s.setString(1, ctx.schema() + "." + index);
            try (var r = s.executeQuery()) { r.next(); if (r.getBoolean(1)) sql(ctx, "ALTER INDEX " + q(ctx.schema()) + "." + q(index) + " RENAME TO " + q(DataRules.constraintName("x", t.id(), to))); }
        }
    }
    private static boolean constraintExists(Context ctx, Table t, String name) throws SQLException {
        try (var s = ctx.connection().prepareStatement("SELECT 1 FROM pg_catalog.pg_constraint WHERE conrelid = to_regclass(?) AND conname = ?")) {
            s.setString(1, ctx.schema() + "." + t.name()); s.setString(2, name);
            try (var r = s.executeQuery()) { return r.next(); }
        }
    }

    private static void addColumn(Context ctx, Table t, Field f) throws SQLException {
        sql(ctx, "ALTER TABLE " + table(ctx, t) + " ADD COLUMN " + q(f.name()) + " " + DataRules.columnType(f.type()) + (f.required() ? " NOT NULL" : ""));
        if (f.type() == Kind.ENUM) enumCheck(ctx, t, f);
        if (f.unique()) sql(ctx, "ALTER TABLE " + table(ctx, t) + " ADD CONSTRAINT " + q(DataRules.constraintName("u", t.id(), f.name()))
                + " UNIQUE (" + q(f.name()) + ")");
    }
    private static void widen(Context ctx, Table t, WidenType w) throws SQLException {
        String c = q(w.field().name());
        if (w.from() == Kind.ENUM) dropConstraints(ctx, t, w.field().name(), 'c', "e\\_%");
        sql(ctx, "ALTER TABLE " + table(ctx, t) + " ALTER COLUMN " + c + " TYPE " + DataRules.columnType(w.field().type()) + " USING " + c + "::" + DataRules.columnType(w.field().type()));
    }
    private static void enumCheck(Context ctx, Table t, Field f) throws SQLException {
        dropConstraints(ctx, t, f.name(), 'c', "e\\_%");
        String values = f.options().stream().map(o -> {
            if (!o.value().matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("Invalid option");
            return "'" + o.value() + "'";
        }).collect(Collectors.joining(", "));
        String name = DataRules.constraintName("e", t.id(), f.name());
        sql(ctx, "ALTER TABLE " + table(ctx, t) + " ADD CONSTRAINT " + q(name) + " CHECK (" + q(f.name()) + " IN (" + values + "))");
    }
    /** Drop single-column constraints of one type (and name pattern) on a column, found through the catalog. */
    private static void dropConstraints(Context ctx, Table t, String column, char type, String namePattern) throws SQLException {
        var names = new ArrayList<String>();
        try (var s = ctx.connection().prepareStatement("SELECT c.conname FROM pg_catalog.pg_constraint c JOIN pg_catalog.pg_attribute a"
                + " ON a.attrelid = c.conrelid AND a.attnum = c.conkey[1] WHERE c.conrelid = to_regclass(?) AND c.contype = ?"
                + " AND array_length(c.conkey, 1) = 1 AND a.attname = ?" + (namePattern == null ? "" : " AND c.conname LIKE ?"))) {
            s.setString(1, ctx.schema() + "." + t.name()); s.setString(2, String.valueOf(type)); s.setString(3, column);
            if (namePattern != null) s.setString(4, namePattern);
            try (var r = s.executeQuery()) { while (r.next()) names.add(r.getString(1)); }
        }
        for (String name : names) {
            if (!name.matches("[a-z0-9_]{1,63}")) throw new SQLException("Unexpected constraint name");
            sql(ctx, "ALTER TABLE " + table(ctx, t) + " DROP CONSTRAINT " + "\"" + name + "\"");
        }
    }

    private static PlatformException failed(Op step, SQLException e) {
        var s = step == null ? null : step.step();
        String state = e.getSQLState();
        String reason = "23502".equals(state) ? "存在空值" : "23505".equals(state) ? "存在重复值" : "23514".equals(state) ? "存在不允许的值"
                : "23503".equals(state) ? "存在无效引用" : "57014".equals(state) || "55P03".equals(state) ? "执行超时或等待锁超时" : "数据库拒绝了变更";
        return new PlatformException(ErrorCode.CONFLICT, "迁移未完成，没有任何变更生效：" + (s == null ? "" : s.action() + " " + s.entity()
                + (s.field() == null ? "" : "." + s.field()) + " ") + reason,
                detail("entity", s == null ? null : s.entity(), "field", s == null ? null : s.field(), "rule", "migration",
                        "hint", "重新生成计划查看数据检查结果；修正数据后再应用"));
    }
    static String table(Context ctx, Table t) { return q(ctx.schema()) + "." + q(t.name()); }
    static String q(String identifier) { return DataRules.quote(identifier); }
    private static String list(List<String> columns) { return columns.stream().map(SchemaDdl::q).collect(Collectors.joining(", ")); }
    static void sql(Context ctx, String sql) throws SQLException { try (var s = ctx.connection().createStatement()) { s.execute(sql); } }
}

package io.dsh.runtime.persistence;

import com.fasterxml.jackson.databind.JsonNode;
import io.dsh.runtime.contract.*;
import io.dsh.runtime.contract.DataModel.*;
import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import static io.dsh.runtime.persistence.DataRules.detail;

/**
 * One thread, connection and transaction. Failure is latched even if guest code catches it.
 * Diagnostics name entities, fields and rules only; values and database messages are never echoed.
 */
public final class BusinessSession implements AutoCloseable {
    private static final ScheduledExecutorService WATCHDOG = Executors.newScheduledThreadPool(1,
            Thread.ofPlatform().daemon().name("dsh-jdbc-deadline").factory());
    /** "(column)=(" in a key violation detail, independent of the server message language; values are never read. */
    private static final java.util.regex.Pattern KEY_COLUMN = java.util.regex.Pattern.compile("\\(([a-z][a-z0-9_]{0,47})\\)=\\(");
    private static final int MAX_ROWS = 100, MAX_GROUPS = 1000, MAX_CONDITIONS = 32, MAX_DEPTH = 3, MAX_INCLUDES = 4;
    private final DataAccess access;
    private final AutoCloseable permit;
    private final Connection connection;
    private final boolean readOnly;
    private final long deadline;
    /** The transaction-local statement_timeout last sent; each statement must run with min(2 s, remaining budget). */
    private long statementTimeout;
    private final Thread owner = Thread.currentThread();
    private final ScheduledFuture<?> timeout;
    private volatile Statement active;
    private volatile boolean failed, expired, finished;
    private int operations;
    private DataAccess.Resource current;
    private String operation;

    public BusinessSession(ConnectionPools pools, DataAccess access, boolean readOnly, long timeoutMillis) {
        this(pools, access, readOnly, timeoutMillis, null);
    }

    /**
     * @param permit released when the session closes (also when opening fails): the database concurrency permit this
     *               session was admitted with, or null when the caller holds one for longer (a function call)
     */
    public BusinessSession(ConnectionPools pools, DataAccess access, boolean readOnly, long timeoutMillis, AutoCloseable permit) {
        this.permit = permit;
        try {
            if (timeoutMillis < 1 || timeoutMillis > 10000) throw DataRules.invalid("Transaction deadline must be 1..10000ms");
            if (!readOnly && !access.writable()) throw new PlatformException(ErrorCode.FORBIDDEN, "Read-only capability");
        } catch (RuntimeException e) { releasePermit(); throw e; }
        this.access = access; this.readOnly = readOnly;
        this.deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        Connection opened = null;
        try {
            opened = pools.acquire(access.credentials()); this.connection = opened;
            connection.setReadOnly(readOnly); connection.setAutoCommit(false);
            // One round trip (BEGIN travels with it): switch from the shared login role to the application's runtime role
            // for this transaction only, then the transaction-local settings and the role checks. Every name is
            // schema-qualified because the statement is resolved before its search_path setting applies. The role name
            // comes from the trusted catalog and matches DataRules.RUNTIME_ROLE.
            try (var s = connection.prepareStatement("SET LOCAL ROLE " + DataRules.quote(access.role()) + ";"
                    + " SELECT pg_catalog.set_config('search_path', 'pg_catalog', true),"
                    + " pg_catalog.set_config('statement_timeout', ?, true), pg_catalog.set_config('lock_timeout', ?, true),"
                    + " pg_catalog.set_config('idle_in_transaction_session_timeout', ?, true),"
                    + " current_user, session_user,"
                    + " r.rolsuper OR r.rolcreaterole OR r.rolcreatedb OR r.rolbypassrls OR r.rolcanlogin"
                    + " OR EXISTS(SELECT 1 FROM pg_catalog.pg_auth_members m WHERE m.member = r.oid),"
                    + " l.rolsuper OR l.rolcreaterole OR l.rolcreatedb OR l.rolbypassrls OR l.rolinherit"
                    + " FROM pg_catalog.pg_roles r, pg_catalog.pg_roles l WHERE r.rolname = current_user AND l.rolname = session_user")) {
                statementTimeout = Math.max(1, Math.min(2000, remaining()));
                s.setString(1, Long.toString(statementTimeout));
                s.setString(2, Long.toString(Math.max(1, Math.min(500, remaining()))));
                s.setString(3, Long.toString(Math.max(1, remaining())));
                boolean rows = s.execute();
                while (!rows && s.getUpdateCount() != -1) rows = s.getMoreResults();
                try (var result = s.getResultSet()) {
                    // The application role: unprivileged, cannot log in, member of nothing. The login role: unprivileged
                    // and NOINHERIT, so it has no privileges of its own outside SET ROLE.
                    if (result == null || !result.next() || !result.getString(5).equals(access.role())
                            || !result.getString(6).equals(access.credentials().username()) || result.getBoolean(7) || result.getBoolean(8))
                        throw new PlatformException(ErrorCode.FORBIDDEN, "Business connection must switch to an unprivileged application role");
                }
            }
            if (remaining() <= 0) throw new PlatformException(ErrorCode.RESOURCE_LIMIT, "Transaction deadline exceeded");
            timeout = WATCHDOG.schedule(this::expire, remaining(), TimeUnit.MILLISECONDS);
        } catch (Exception error) {
            if (opened != null) {
                try { opened.rollback(); } catch (SQLException ignored) {}
                try { opened.close(); } catch (SQLException ignored) {}
            }
            releasePermit();
            if (error instanceof PlatformException platform) throw platform;
            throw new PlatformException(ErrorCode.INTERNAL_ERROR, "Business connection unavailable");
        }
    }

    /** Rows of one page; {@code include} expands REF fields. {@code withTotal} is honored by {@link #page}. */
    public List<Map<String,Object>> select(String entity, Query query) {
        return call("select", () -> {
            var resource = resource(entity);
            Query q = query == null ? Query.all() : query;
            int limit = q.limit() == null ? 50 : q.limit(), offset = q.offset() == null ? 0 : q.offset();
            if (limit < 1 || limit > MAX_ROWS || offset < 0 || offset > 10000)
                throw DataRules.invalid("limit 需在 1..100，offset 需在 0..10000", detail("entity", name(resource), "rule", "pagination"));
            var include = q.include() == null ? Map.<String, List<String>>of() : q.include();
            if (include.size() > MAX_INCLUDES) throw DataRules.invalid("include 最多 " + MAX_INCLUDES + " 个", detail("entity", name(resource), "rule", "include"));
            var selected = q.fields() == null ? null : new ArrayList<>(q.fields());
            for (String ref : include.keySet()) {
                var f = field(resource, ref);
                if (f.type() != Kind.REF) throw DataRules.invalid("include 只能展开 REF 字段", detail("entity", name(resource), "field", ref, "rule", "include"));
                if (selected != null && !selected.contains(ref)) selected.add(ref);
            }
            var values = new ArrayList<Object>();
            String sql = "SELECT " + projection(resource, selected) + " FROM " + table(resource) + where(resource, q.where(), values, false);
            sql += order(resource, q.orderBy()) + " LIMIT ? OFFSET ?"; values.add(limit); values.add(offset);
            var rows = rows(sql, values, MAX_ROWS);
            for (var entry : include.entrySet()) expand(resource, rows, entry.getKey(), entry.getValue());
            return rows;
        });
    }

    /** {@code {rows, total}}: one page plus the number of matching rows. */
    public Map<String,Object> page(String entity, Query query) {
        var rows = select(entity, query);
        long total = count(entity, query == null ? null : query.where());
        var result = new LinkedHashMap<String,Object>(); result.put("rows", rows); result.put("total", total);
        return result;
    }

    public long count(String entity, Object where) {
        return call("count", () -> {
            var resource = resource(entity);
            var values = new ArrayList<Object>();
            var rows = rows("SELECT count(*) AS total FROM " + table(resource) + where(resource, where, values, false), values, 1);
            return ((Number) rows.getFirst().get("total")).longValue();
        });
    }

    /** Grouped metrics: count, sum, avg, min, max; at most 3 group fields and 1000 groups. Sums and averages are decimal strings. */
    public List<Map<String,Object>> aggregate(String entity, Aggregate aggregate) {
        return call("aggregate", () -> {
            var resource = resource(entity);
            String e = name(resource);
            if (aggregate == null || aggregate.metrics() == null || aggregate.metrics().isEmpty() || aggregate.metrics().size() > 8)
                throw DataRules.invalid("aggregate 需要 1–8 个 metrics", detail("entity", e, "rule", "aggregate"));
            var groups = aggregate.groupBy() == null ? List.<String>of() : aggregate.groupBy();
            if (groups.size() > 3 || new HashSet<>(groups).size() != groups.size())
                throw DataRules.invalid("groupBy 最多 3 个不重复字段", detail("entity", e, "rule", "aggregate"));
            var columns = new ArrayList<String>(); var aliases = new HashSet<String>();
            for (String g : groups) {
                readable(resource, g);
                if (kind(resource, g) == Kind.JSON) throw DataRules.invalid("JSON 字段不能分组", detail("entity", e, "field", g, "rule", "aggregate"));
                columns.add(DataRules.quote(g)); aliases.add(g);
            }
            for (var m : aggregate.metrics()) {
                if (m == null || m.fn() == null || m.as() == null || !DataRules.echoable(m.as()) || !aliases.add(m.as()))
                    throw DataRules.invalid("每个 metric 需要 fn 和不重复的 as（小写字母开头）", detail("entity", e, "rule", "aggregate"));
                String fn = m.fn().toLowerCase(Locale.ROOT), alias = DataRules.quote(m.as());
                if (fn.equals("count") && m.field() == null) { columns.add("count(*) AS " + alias); continue; }
                readable(resource, m.field());
                Kind k = kind(resource, m.field());
                String column = DataRules.quote(m.field());
                switch (fn) {
                    case "count" -> columns.add("count(" + column + ") AS " + alias);
                    case "sum", "avg" -> {
                        if (k != Kind.INTEGER && k != Kind.DECIMAL)
                            throw DataRules.invalid(fn + " 只适用于 INTEGER 或 DECIMAL 字段", detail("entity", e, "field", m.field(), "rule", "aggregate"));
                        columns.add("round(" + fn + "(" + column + ")::numeric, 8) AS " + alias);
                    }
                    case "min", "max" -> {
                        if (!Set.of(Kind.INTEGER, Kind.DECIMAL, Kind.DATE, Kind.TIMESTAMP, Kind.TEXT, Kind.ENUM).contains(k))
                            throw DataRules.invalid(fn + " 不适用于该字段类型", detail("entity", e, "field", m.field(), "rule", "aggregate"));
                        columns.add(fn + "(" + column + ") AS " + alias);
                    }
                    default -> throw DataRules.invalid("fn 只能是 count、sum、avg、min、max", detail("entity", e, "rule", "aggregate"));
                }
            }
            var values = new ArrayList<Object>();
            String sql = "SELECT " + String.join(", ", columns) + " FROM " + table(resource) + where(resource, aggregate.where(), values, false);
            if (!groups.isEmpty()) {
                String grouped = groups.stream().map(DataRules::quote).collect(Collectors.joining(", "));
                sql += " GROUP BY " + grouped + " ORDER BY " + grouped;
            }
            return rows(sql + " LIMIT " + (MAX_GROUPS + 1), values, MAX_GROUPS);
        });
    }

    public Map<String,Object> get(String entity, UUID id) {
        if (id == null) { fail(); throw DataRules.invalid("get 需要 id", detail("entity", DataRules.echoable(entity) ? entity : null, "rule", "id")); }
        var rows = select(entity, new Query(List.of(new Condition("id", Operator.EQ, id.toString())), null, null, 1, null));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public Map<String,Object> insert(String entity, Map<String,Object> data) {
        return call("insert", () -> {
            var resource = resource(entity);
            writeRequired(resource);
            var values = checkedValues(resource, data, true);
            var columns = new ArrayList<>(values.keySet());
            var parameters = new ArrayList<>(values.values());
            columns.add("id"); parameters.add(UUID.randomUUID());
            String sql = "INSERT INTO " + table(resource) + " (" + columns.stream().map(DataRules::quote).collect(Collectors.joining(", "))
                    + ") VALUES (" + String.join(", ", Collections.nCopies(parameters.size(), "?")) + ") RETURNING " + projection(resource, null);
            return rows(sql, parameters, MAX_ROWS).getFirst();
        });
    }

    public int update(String entity, Map<String,Object> data, Object where) {
        return call("update", () -> {
            var resource = resource(entity);
            writeRequired(resource);
            var checked = checkedValues(resource, data, false);
            if (checked.isEmpty()) throw DataRules.invalid("update 至少需要一个字段", detail("entity", name(resource), "rule", "values"));
            var values = new ArrayList<>(checked.values());
            String assignments = checked.keySet().stream().map(n -> DataRules.quote(n) + " = ?").collect(Collectors.joining(", "));
            String sql = "UPDATE " + table(resource) + " SET " + assignments + ", version = version + 1, updated_at = CURRENT_TIMESTAMP"
                    + where(resource, where, values, true) + " RETURNING id";
            return rows(sql, values, MAX_ROWS).size();
        });
    }

    public int delete(String entity, Object where) {
        return call("delete", () -> {
            var resource = resource(entity);
            writeRequired(resource);
            var values = new ArrayList<Object>();
            return rows("DELETE FROM " + table(resource) + where(resource, where, values, true) + " RETURNING id", values, MAX_ROWS).size();
        });
    }

    public int updateIfVersion(String entity, UUID id, long version, Map<String,Object> values) {
        if (id == null || version < 1 || version > 9007199254740991L) {
            fail();
            throw DataRules.invalid("updateIfVersion 需要 id 和正整数 version", detail("entity", DataRules.echoable(entity) ? entity : null, "rule", "version"));
        }
        int affected = update(entity, values, List.of(new Condition("id", Operator.EQ, id.toString()), new Condition("version", Operator.EQ, version)));
        if (affected != 1) {
            fail();
            throw new PlatformException(ErrorCode.CONFLICT, "版本冲突或该行不可访问", detail("entity", entity, "rule", "version_conflict",
                    "hint", "重新读取该行的最新 version 后再更新"));
        }
        return affected;
    }

    public int decrementIfEnough(String entity, Object where, String fieldName, long amount) {
        return call("decrementIfEnough", () -> {
            var resource = resource(entity);
            writeRequired(resource);
            var field = field(resource, fieldName);
            if (field.type() != Kind.INTEGER || !Boolean.TRUE.equals(field.writable()) || !Boolean.TRUE.equals(field.readable())
                    || amount < 1 || amount > 9007199254740991L)
                throw DataRules.invalid("decrementIfEnough 只适用于可读写的 INTEGER 字段，扣减量为正整数",
                        detail("entity", name(resource), "field", fieldName, "rule", "decrement"));
            var values = new ArrayList<Object>(); values.add(amount);
            String column = DataRules.quote(fieldName);
            String set = column + " = " + column + " - ?, version = version + 1, updated_at = CURRENT_TIMESTAMP";
            String sql = "UPDATE " + table(resource) + " SET " + set + where(resource, where, values, true) + " AND " + column + " >= ? RETURNING id";
            values.add(amount);
            return rows(sql, values, MAX_ROWS).size();
        });
    }

    public void fail() { failed = true; }
    public boolean rollbackOnly() { return failed || expired; }
    public void commit(Object result) {
        guard();
        try {
            DataJson.bound(result);
            if (failed || expired || remaining() <= 0) throw new PlatformException(ErrorCode.TRANSACTION_ABORTED, "Transaction cannot commit");
            // Do not label a failed COMMIT as a known rollback: the server may already have committed.
            try { connection.commit(); }
            catch (SQLException error) {
                failed = true;
                throw new PlatformException(ErrorCode.COMMIT_UNKNOWN, "Commit outcome unknown; do not retry blindly");
            }
            finished = true;
            timeout.cancel(false);
        } catch (RuntimeException error) { failed = true; throw error; }
    }

    /** Dry run: verify the transaction could have committed, then roll it back. */
    public void rollbackAfterSuccess(Object result) {
        guard();
        try {
            DataJson.bound(result);
            if (failed || expired || remaining() <= 0) throw new PlatformException(ErrorCode.TRANSACTION_ABORTED, "Transaction cannot commit");
            try { connection.rollback(); } catch (SQLException ignored) {}
            finished = true;
            timeout.cancel(false);
        } catch (RuntimeException error) { failed = true; throw error; }
    }

    @Override public void close() {
        try {
            timeout.cancel(false);
            if (!finished) try { connection.rollback(); } catch (SQLException ignored) {}
            finished = true;
            try { connection.close(); } catch (SQLException ignored) {}
        } finally { releasePermit(); }
    }

    private void releasePermit() {
        if (permit != null) try { permit.close(); } catch (Exception ignored) { /* A permit release does not fail. */ }
    }

    private void expire() {
        expired = true; failed = true;
        Statement statement = active;
        if (statement != null) try { statement.cancel(); } catch (SQLException ignored) {}
        // The database also enforces statement and idle-in-transaction deadlines.
    }
    private long remaining() { return TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()); }
    private void guard() {
        if (Thread.currentThread() != owner || finished) { fail(); throw DataRules.invalid("Invalid transaction lifecycle"); }
        if (expired || remaining() <= 0) {
            fail();
            throw new PlatformException(ErrorCode.RESOURCE_LIMIT, "事务超出时限", detail("rule", "deadline", "hint", "减少数据操作次数或单次处理的行数"));
        }
        if (failed) throw new PlatformException(ErrorCode.TRANSACTION_ABORTED, "事务已标记回滚，之后的数据操作都会失败",
                detail("rule", "rollback_only", "hint", "第一次数据操作失败后不要继续写入；修复首个错误"));
    }
    private <T> T call(String op, SqlWork<T> work) {
        try {
            current = null; operation = op;
            guard();
            if (++operations > 100) throw new PlatformException(ErrorCode.RESOURCE_LIMIT, "单次事务最多 100 次数据操作", detail("rule", "operation_budget"));
            return work.run();
        } catch (SQLException error) {
            failed = true;
            throw databaseFailure(error);
        } catch (RuntimeException error) { failed = true; throw error; }
    }
    private PlatformException databaseFailure(SQLException error) {
        String state = error.getSQLState();
        String entity = current == null ? null : name(current);
        String field = null;
        if (error instanceof org.postgresql.util.PSQLException pg && pg.getServerErrorMessage() != null && current != null) {
            var server = pg.getServerErrorMessage();
            field = known(server.getColumn());
            String constraint = server.getConstraint();
            if (field == null && constraint != null) for (var f : current.definition().fields())
                for (String kind : List.of("u", "f", "e")) if (constraint.equals(DataRules.constraintName(kind, current.id(), f.name()))) field = f.name();
            // Generated constraint names may be truncated; take only the column name from "Key (column)=(...)".
            var key = server.getDetail() == null ? null : KEY_COLUMN.matcher(server.getDetail());
            if (field == null && key != null && key.find()) field = known(key.group(1));
        }
        // A delete can only violate a foreign key by still being referenced; inserts and updates by a missing target.
        boolean stillReferenced = "delete".equals(operation);
        String referencing = entity == null ? null : access.resources().values().stream()
                .filter(r -> r.definition().fields().stream().anyMatch(f -> f.type() == Kind.REF && entity.equals(f.target())))
                .map(BusinessSession::name).sorted().collect(Collectors.joining("、"));
        if ("23505".equals(state)) return new PlatformException(ErrorCode.CONFLICT, field == null ? "违反唯一约束" : "字段 " + field + " 的值已存在（唯一约束）",
                detail("entity", entity, "field", field, "rule", "unique", "hint", "写入前先查询是否已存在，或换一个值"));
        if ("23502".equals(state)) return new PlatformException(ErrorCode.VALIDATION_ERROR, field == null ? "必填字段缺失" : "字段 " + field + " 为必填",
                detail("entity", entity, "field", field, "rule", "required"));
        if ("23503".equals(state)) return stillReferenced
                ? new PlatformException(ErrorCode.CONFLICT, "该行仍被" + (referencing == null || referencing.isEmpty() ? "其他数据" : "实体 " + referencing + " ") + "引用，不能删除",
                        detail("entity", entity, "rule", "referenced", "hint", "先删除或改掉引用它的行"))
                : new PlatformException(ErrorCode.VALIDATION_ERROR, field == null ? "引用的行不存在" : "字段 " + field + " 引用的行不存在",
                        detail("entity", entity, "field", field, "rule", "ref_missing", "hint", "REF 字段的值必须是目标实体中已存在行的 id"));
        if ("23514".equals(state)) return new PlatformException(ErrorCode.VALIDATION_ERROR, field == null ? "值不在允许范围内" : "字段 " + field + " 的值不在允许范围内",
                detail("entity", entity, "field", field, "rule", "check"));
        if (state != null && state.startsWith("23")) return new PlatformException(ErrorCode.CONFLICT, "违反数据约束", detail("entity", entity, "rule", "constraint"));
        if ("40001".equals(state) || "40P01".equals(state)) return new PlatformException(ErrorCode.CONFLICT, "并发冲突，事务已回滚",
                detail("entity", entity, "rule", "concurrency", "hint", "可由调用方稍后重试整个动作"));
        if ("42501".equals(state)) return new PlatformException(ErrorCode.FORBIDDEN, "数据库拒绝了该操作", detail("entity", entity, "rule", "permission"));
        if ("57014".equals(state) || "55P03".equals(state)) return new PlatformException(ErrorCode.RESOURCE_LIMIT, "数据库语句或锁等待超时",
                detail("entity", entity, "rule", "timeout"));
        return new PlatformException(ErrorCode.INTERNAL_ERROR, "数据库操作失败", detail("entity", entity, "rule", "database"));
    }
    private String known(String column) {
        if (column == null || current == null) return null;
        return current.definition().fields().stream().anyMatch(f -> f.name().equals(column)) ? column : null;
    }
    private void writeRequired(DataAccess.Resource resource) {
        if (readOnly || !access.writable()) throw new PlatformException(ErrorCode.FORBIDDEN, "只读事务不能写入", detail("rule", "read_only"));
    }
    private DataAccess.Resource resource(String name) {
        if (!DataRules.echoable(name) || DataRules.reserved(name))
            throw DataRules.invalid("实体名无效", detail("rule", "identifier", "hint", "实体名为小写字母开头的字母、数字或下划线"));
        var resource = access.resources().get(name);
        if (resource == null) throw new PlatformException(ErrorCode.NOT_FOUND, "实体 " + name + " 不存在或尚未在当前环境建表",
                detail("entity", name, "rule", "unknown_entity", "hint", "检查 schema/ 中的实体名，并确认表结构已应用到 dev"));
        current = resource;
        return resource;
    }
    private static String name(DataAccess.Resource r) { return r.definition().name(); }
    private String table(DataAccess.Resource r) { return DataRules.quote(access.schema()) + "." + DataRules.quote(r.table()); }
    private Field field(DataAccess.Resource r, String name) {
        String entity = name(r);
        if (!DataRules.echoable(name)) throw DataRules.invalid("字段名无效", detail("entity", entity, "rule", "identifier"));
        return r.definition().fields().stream().filter(f -> f.name().equals(name)).findFirst()
                .orElseThrow(() -> DataRules.invalid("实体 " + entity + " 没有字段 " + name,
                        detail("entity", entity, "field", name, "rule", "unknown_field", "hint", "对照 schema/" + entity + ".json 或 .dsh/types.d.ts 中的字段名")));
    }
    private void readable(DataAccess.Resource r, String name) {
        if (name != null && r.systemFields().contains(name)) return;
        if (!Boolean.TRUE.equals(field(r, name).readable()))
            throw new PlatformException(ErrorCode.FORBIDDEN, "字段 " + name + " 不可读", detail("entity", name(r), "field", name, "rule", "not_readable"));
    }
    private String projection(DataAccess.Resource r, List<String> selected) {
        var columns = new ArrayList<String>();
        if (selected == null) {
            columns.addAll(r.systemFields());
            r.definition().fields().stream().filter(f -> Boolean.TRUE.equals(f.readable())).forEach(f -> columns.add(f.name()));
        } else {
            if (selected.isEmpty() || selected.size() > DataRules.MAX_FIELDS + 6)
                throw DataRules.invalid("fields 需要 1–106 个字段", detail("entity", name(r), "rule", "projection"));
            for (String name : selected) {
                readable(r, name);
                if (columns.contains(name)) throw DataRules.invalid("fields 中字段重复", detail("entity", name(r), "field", name, "rule", "projection"));
                columns.add(name);
            }
        }
        return columns.stream().map(DataRules::quote).collect(Collectors.joining(", "));
    }
    private String order(DataAccess.Resource r, List<Sort> sorts) {
        if (sorts == null || sorts.isEmpty()) return " ORDER BY id";
        if (sorts.size() > 3) throw DataRules.invalid("排序字段最多 3 个", detail("entity", name(r), "rule", "sort"));
        var parts = new ArrayList<String>();
        for (var sort : sorts) {
            if (sort == null) throw DataRules.invalid("排序格式无效", detail("entity", name(r), "rule", "sort"));
            readable(r, sort.field());
            parts.add(DataRules.quote(sort.field()) + (Boolean.TRUE.equals(sort.descending()) ? " DESC" : " ASC"));
        }
        return " ORDER BY " + String.join(", ", parts);
    }
    /** Replace REF ids by {id, ...fields} of the target rows; {id} only when the target row no longer exists. */
    private void expand(DataAccess.Resource r, List<Map<String,Object>> rows, String ref, List<String> fields) throws SQLException {
        var f = field(r, ref);
        var target = access.resources().get(f.target());
        if (target == null) throw new PlatformException(ErrorCode.NOT_FOUND, "REF 目标 " + f.target() + " 不可用", detail("entity", name(r), "field", ref, "rule", "include"));
        var ids = rows.stream().map(row -> row.get(ref)).filter(Objects::nonNull).map(Object::toString).distinct().toList();
        if (ids.isEmpty()) return;
        var selected = new ArrayList<String>(); selected.add("id");
        if (fields != null) for (String name : fields) if (!name.equals("id")) selected.add(name);
        var saved = current;
        current = target;
        var values = new ArrayList<Object>();
        for (String id : ids) values.add(UUID.fromString(id));
        String sql = "SELECT " + projection(target, selected) + " FROM " + table(target) + " WHERE id IN ("
                + String.join(", ", Collections.nCopies(ids.size(), "?")) + ")";
        var byId = new HashMap<String, Map<String,Object>>();
        for (var row : rows(sql, values, MAX_ROWS)) byId.put(row.get("id").toString(), row);
        current = saved;
        for (var row : rows) {
            Object id = row.get(ref);
            if (id != null) row.put(ref, byId.getOrDefault(id.toString(), new LinkedHashMap<>(Map.of("id", id.toString()))));
        }
    }
    private Map<String,Object> checkedValues(DataAccess.Resource r, Map<String,Object> data, boolean insert) {
        String entity = name(r);
        if (data == null || data.size() > DataRules.MAX_FIELDS) throw DataRules.invalid("values 必须是最多 100 个字段的对象", detail("entity", entity, "rule", "values"));
        var result = new LinkedHashMap<String,Object>();
        for (var entry : data.entrySet()) {
            if (entry.getKey() != null && DataRules.SYSTEM_FIELDS.contains(entry.getKey()))
                throw DataRules.invalid("系统字段 " + entry.getKey() + " 由平台维护，不能写入", detail("entity", entity, "field", entry.getKey(), "rule", "system_field"));
            var f = field(r, entry.getKey());
            if (!Boolean.TRUE.equals(f.writable()))
                throw new PlatformException(ErrorCode.FORBIDDEN, "字段 " + f.name() + " 不可写", detail("entity", entity, "field", f.name(), "rule", "not_writable"));
            result.put(f.name(), value(r, f, entry.getValue()));
        }
        if (insert) for (var f : r.definition().fields())
            if (f.required() && (!result.containsKey(f.name()) || result.get(f.name()) == null))
                throw DataRules.invalid("字段 " + f.name() + " 为必填", detail("entity", entity, "field", f.name(), "rule", "required",
                        "hint", "insert 时提供 " + f.name() + "，必要时先校验 input"));
        return result;
    }
    private Field system(String name) {
        Kind kind = switch (name) {
            case "id" -> Kind.UUID; case "version" -> Kind.INTEGER; default -> Kind.TIMESTAMP;
        };
        return new Field(name, kind, false, true, false, false);
    }
    private Field column(DataAccess.Resource r, String name) { return r.systemFields().contains(name) ? system(name) : field(r, name); }
    private Kind kind(DataAccess.Resource r, String name) { return column(r, name).type(); }

    /** Predicate tree: a condition, an array (AND) or {and:[...]} / {or:[...]}; at most 3 levels and 32 conditions. */
    private String where(DataAccess.Resource r, Object where, List<Object> values, boolean required) {
        JsonNode tree = where == null ? null : DataJson.MAPPER.valueToTree(where);
        int[] count = {0};
        String predicate = tree == null || tree.isNull() ? "" : node(r, tree, values, 1, count);
        if (required && predicate.isEmpty())
            throw DataRules.invalid("update/delete 必须带显式 where 条件", detail("entity", name(r), "rule", "where_required"));
        var predicates = new ArrayList<String>();
        if (!predicate.isEmpty()) predicates.add(predicate);
        return predicates.isEmpty() ? "" : " WHERE " + String.join(" AND ", predicates);
    }
    private String node(DataAccess.Resource r, JsonNode node, List<Object> values, int depth, int[] count) {
        String entity = name(r);
        if (depth > MAX_DEPTH + 1) throw DataRules.invalid("条件嵌套最多 3 层", detail("entity", entity, "rule", "where_depth"));
        if (node.isArray()) return group(r, node, " AND ", values, depth, count);
        if (!node.isObject()) throw DataRules.invalid("条件需要 {field, op, value}、{and:[...]} 或 {or:[...]}", detail("entity", entity, "rule", "condition"));
        if (node.size() == 1 && (node.has("and") || node.has("or"))) {
            var children = node.has("and") ? node.get("and") : node.get("or");
            if (!children.isArray()) throw DataRules.invalid("and/or 的值必须是数组", detail("entity", entity, "rule", "condition"));
            return group(r, children, node.has("and") ? " AND " : " OR ", values, depth, count);
        }
        if (++count[0] > MAX_CONDITIONS) throw DataRules.invalid("条件最多 32 个", detail("entity", entity, "rule", "where_limit"));
        return condition(r, node, values);
    }
    private String group(DataAccess.Resource r, JsonNode children, String joiner, List<Object> values, int depth, int[] count) {
        if (children.isEmpty()) {
            if (depth == 1 && joiner.equals(" AND ")) return "";
            throw DataRules.invalid("and/or 不能为空", detail("entity", name(r), "rule", "condition"));
        }
        var parts = new ArrayList<String>();
        for (var child : children) { String part = node(r, child, values, depth + 1, count); if (!part.isEmpty()) parts.add(part); }
        return parts.isEmpty() ? "" : "(" + String.join(joiner, parts) + ")";
    }
    private String condition(DataAccess.Resource r, JsonNode node, List<Object> values) {
        String entity = name(r);
        var known = Set.of("field", "op", "value");
        node.fieldNames().forEachRemaining(k -> { if (!known.contains(k))
            throw DataRules.invalid("条件只支持 field、op、value", detail("entity", entity, "rule", "condition", "hint", "嵌套条件写成 {and:[...]} 或 {or:[...]}")); });
        String name = node.path("field").isTextual() ? node.get("field").asText() : null;
        Operator op;
        try { op = Operator.valueOf(node.path("op").asText("")); }
        catch (IllegalArgumentException e) {
            throw DataRules.invalid("不支持的操作符", detail("entity", entity, "field", DataRules.echoable(name) ? name : null, "rule", "condition",
                    "hint", "op 取值 EQ、NE、LT、LTE、GT、GTE、IN、NOT_IN、IS_NULL、CONTAINS、STARTS_WITH、BETWEEN"));
        }
        readable(r, name);
        Field f = column(r, name);
        String column = DataRules.quote(name);
        if (f.type() == Kind.JSON) throw DataRules.invalid("JSON 字段不支持作为条件", detail("entity", entity, "field", name, "rule", "condition"));
        Object value = node.has("value") ? DataJson.MAPPER.convertValue(node.get("value"), Object.class) : null;
        switch (op) {
            case IS_NULL -> {
                if (!(value instanceof Boolean b)) throw DataRules.invalid("IS_NULL 的 value 必须是布尔值", detail("entity", entity, "field", name, "rule", "condition"));
                return column + (b ? " IS NULL" : " IS NOT NULL");
            }
            case IN, NOT_IN -> {
                if (!(value instanceof List<?> list) || list.isEmpty() || list.size() > 50)
                    throw DataRules.invalid(op + " 的 value 必须是 1..50 个值的数组", detail("entity", entity, "field", name, "rule", "condition"));
                for (Object v : list) {
                    if (v == null) throw DataRules.invalid(op + " 的值不能为 null", detail("entity", entity, "field", name, "rule", "condition"));
                    values.add(value(r, f, v));
                }
                return column + (op == Operator.NOT_IN ? " NOT IN (" : " IN (") + String.join(", ", Collections.nCopies(list.size(), "?")) + ")";
            }
            case CONTAINS, STARTS_WITH -> {
                if (f.type() != Kind.TEXT) throw DataRules.invalid(op + " 只适用于 TEXT 字段", detail("entity", entity, "field", name, "rule", "condition"));
                if (!(value instanceof String s) || s.isEmpty() || s.length() > 200)
                    throw DataRules.invalid(op + " 的 value 必须是 1–200 个字符的字符串", detail("entity", entity, "field", name, "rule", "condition"));
                String escaped = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
                values.add(op == Operator.CONTAINS ? "%" + escaped + "%" : escaped + "%");
                return column + " ILIKE ? ESCAPE '\\'";
            }
            case BETWEEN -> {
                if (!(value instanceof List<?> list) || list.size() != 2 || list.contains(null))
                    throw DataRules.invalid("BETWEEN 的 value 必须是 [下限, 上限]", detail("entity", entity, "field", name, "rule", "condition"));
                if (!Set.of(Kind.INTEGER, Kind.DECIMAL, Kind.DATE, Kind.TIMESTAMP, Kind.TEXT).contains(f.type()))
                    throw DataRules.invalid("BETWEEN 不适用于该字段类型", detail("entity", entity, "field", name, "rule", "condition"));
                values.add(value(r, f, list.get(0))); values.add(value(r, f, list.get(1)));
                return column + " BETWEEN ? AND ?";
            }
            default -> {
                if (value == null) throw DataRules.invalid("与 null 比较请使用 IS_NULL", detail("entity", entity, "field", name, "rule", "condition"));
                String operator = switch (op) { case EQ -> "="; case NE -> "<>"; case LT -> "<"; case LTE -> "<="; case GT -> ">"; default -> ">="; };
                values.add(value(r, f, value));
                return column + " " + operator + " ?";
            }
        }
    }
    private Object value(DataAccess.Resource r, Field field, Object value) {
        if (value == null) return null;
        Kind kind = field.type();
        try {
            return switch (kind) {
                case TEXT -> { if (!(value instanceof String s) || s.length() > 4096) throw new IllegalArgumentException(); yield s; }
                case INTEGER -> {
                    if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue() != Math.rint(n.doubleValue()))
                        throw new IllegalArgumentException();
                    long integer = new BigDecimal(value.toString()).longValueExact();
                    if (integer < -9007199254740991L || integer > 9007199254740991L) throw new IllegalArgumentException();
                    yield integer;
                }
                case DECIMAL -> {
                    if (!(value instanceof String s) || !s.matches("-?[0-9]{1,20}(\\.[0-9]{1,8})?")) throw new IllegalArgumentException();
                    yield new BigDecimal(s);
                }
                case BOOLEAN -> { if (!(value instanceof Boolean)) throw new IllegalArgumentException(); yield value; }
                case UUID, REF -> java.util.UUID.fromString(value.toString());
                case TIMESTAMP -> OffsetDateTime.parse(value.toString());
                case DATE -> { if (!(value instanceof String s) || !s.matches("\\d{4}-\\d{2}-\\d{2}")) throw new IllegalArgumentException(); yield LocalDate.parse(s); }
                case ENUM -> {
                    if (!(value instanceof String s) || field.options().stream().noneMatch(o -> o.value().equals(s))) {
                        String allowed = field.options().stream().map(Option::value).limit(20).collect(Collectors.joining(", "));
                        throw DataRules.invalid("字段 " + field.name() + " 只能取 " + allowed,
                                detail("entity", name(r), "field", field.name(), "rule", "enum", "expected", "ENUM"));
                    }
                    yield s;
                }
                case JSON -> { String json = DataJson.write(value); if (json.length() > 8192) throw new IllegalArgumentException(); yield json; }
            };
        } catch (PlatformException e) {
            if ("enum".equals(e.details().get("rule"))) throw e;
            throw DataRules.invalid("字段 " + field.name() + " 需要" + DataRules.expected(kind),
                    detail("entity", name(r), "field", field.name(), "rule", "type", "expected", kind.name()));
        } catch (RuntimeException e) {
            throw DataRules.invalid("字段 " + field.name() + " 需要" + DataRules.expected(kind),
                    detail("entity", name(r), "field", field.name(), "rule", "type", "expected", kind.name()));
        }
    }
    private List<Map<String,Object>> rows(String sql, List<Object> values, int maxRows) throws SQLException {
        // Only a budget below 2 s lowers the timeout; until then the value sent when the session opened still applies.
        long wanted = Math.max(1, Math.min(2000, remaining()));
        if (wanted < statementTimeout) { setLocal("statement_timeout", Long.toString(wanted)); statementTimeout = wanted; }
        try (var statement = connection.prepareStatement(sql)) {
            active = statement; statement.setFetchSize(Math.min(maxRows + 1, 200));
            for (int i = 0; i < values.size(); i++) statement.setObject(i + 1, values.get(i));
            try (var result = statement.executeQuery()) {
                var rows = new ArrayList<Map<String,Object>>();
                var size = new DataJson.ListBound();
                var meta = result.getMetaData();
                while (result.next()) {
                    if (rows.size() >= maxRows) throw new PlatformException(ErrorCode.RESOURCE_LIMIT,
                            maxRows == MAX_GROUPS ? "分组结果不能超过 1000 组" : "单次读取或修改不能超过 100 行",
                            detail("entity", current == null ? null : name(current), "rule", "row_limit", "hint", "缩小 where 条件或分页处理"));
                    var row = new LinkedHashMap<String,Object>();
                    for (int col = 1; col <= meta.getColumnCount(); col++) {
                        Object v = result.getObject(col);
                        if (v instanceof org.postgresql.util.PGobject pg) v = DataJson.read(pg.getValue(), Object.class);
                        else if (v instanceof BigDecimal n) v = n.toPlainString();
                        else if (v instanceof Timestamp t) v = t.toInstant().toString();
                        else if (v instanceof java.sql.Date d) v = d.toLocalDate().toString();
                        else if (v instanceof UUID u) v = u.toString();
                        row.put(meta.getColumnLabel(col), v);
                    }
                    rows.add(row);
                    size.add(row);
                }
                return rows;
            } finally { active = null; }
        }
    }
    private void setLocal(String key, String value) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT pg_catalog.set_config(?, ?, true)")) {
            statement.setString(1, key); statement.setString(2, value); statement.execute();
        }
    }
    @FunctionalInterface private interface SqlWork<T> { T run() throws SQLException; }
}

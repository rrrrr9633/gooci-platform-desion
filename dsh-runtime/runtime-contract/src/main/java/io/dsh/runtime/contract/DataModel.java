package io.dsh.runtime.contract;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Public data-plane contracts. No database credentials appear in response DTOs. */
public final class DataModel {
    private DataModel() {}
    public enum Environment { dev, prod }
    public enum Kind { TEXT, INTEGER, DECIMAL, BOOLEAN, UUID, TIMESTAMP, JSON, DATE, ENUM, REF }
    public enum Operator { EQ, NE, LT, LTE, GT, GTE, IN, NOT_IN, IS_NULL, CONTAINS, STARTS_WITH, BETWEEN }

    /**
     * Entity field. ENUM fields declare {@code options}; REF fields declare {@code target} (an entity of the same
     * application). {@code renamedFrom} is a migration instruction only.
     */
    public record Field(String name, Kind type, Boolean required, Boolean readable, Boolean writable, Boolean unique,
                        String label, List<Option> options, String target, String renamedFrom) {
        public Field(String name, Kind type, Boolean required, Boolean readable, Boolean writable, Boolean unique) {
            this(name, type, required, readable, writable, unique, null, null, null, null);
        }
    }
    public record Option(String value, String label) {}
    public record Index(List<String> fields, Boolean unique) {}
    /** Entity of one application; its table in the application schema has the entity name. */
    public record Definition(String name, List<Field> fields, String label, List<Index> indexes, String renamedFrom) {
        public Definition(String name, List<Field> fields) { this(name, fields, null, null, null); }
    }

    /** Single condition. Query {@code where} also accepts {@code {and:[...]}} / {@code {or:[...]}} trees or an array (AND). */
    public record Condition(String field, Operator op, Object value) {}
    public record Sort(String field, Boolean descending) {}
    /** {@code include} expands REF fields one level: {@code {refField: [targetFields]}}. */
    public record Query(Object where, List<String> fields, List<Sort> orderBy, Integer limit, Integer offset,
                        Boolean withTotal, Map<String, List<String>> include) {
        public Query(Object where, List<String> fields, List<Sort> orderBy, Integer limit, Integer offset) {
            this(where, fields, orderBy, limit, offset, null, null);
        }
        public static Query all() { return new Query(null, null, null, null, null); }
    }
    public record Metric(String fn, String field, String as) {}
    public record Aggregate(Object where, List<String> groupBy, List<Metric> metrics) {}
    public record Mutation(Map<String, Object> values, Object where) {}
    public record SourceView(UUID id, UUID tenantId, String name, String host, int port, String database,
                             String username, String sslMode, boolean active, Instant createdAt) {}
    public record BindingView(UUID id, UUID tenantId, UUID appId, UUID datasourceId, Environment environment,
                              String schema, String role, String state) {}
    public record ResourceView(UUID id, UUID bindingId, Definition definition, String state) {}
}
